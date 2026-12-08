package app.mcorg.pipeline.minecraft

import app.mcorg.config.CacheManager
import app.mcorg.config.CachedItemSourceGraph
import app.mcorg.config.Database
import app.mcorg.config.DatabaseConnectionProvider
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.TestUtils
import app.mcorg.pipeline.failure.AppFailure
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.Runs
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLTransientConnectionException
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Covers the MCO-252 self-invalidating epoch check: [GetItemSourceGraphForVersionStep] must
 * discard a cached graph once `minecraft_version_ingestion.completed_at` reports a completion
 * strictly after the cache was built, and must otherwise serve the cache without hitting the DB
 * more than the bounded [CacheManager.versionIngestionEpoch] TTL allows. JDBC is mocked (no
 * Testcontainers) following the existing [app.mcorg.pipeline.DatabaseStepsTest] pattern; the
 * real-DB rebuild-on-stale scenario is covered by the `database`-tagged
 * [ItemSourceGraphStepsTest].
 */
class GetItemSourceGraphForVersionStepTest {

    private val mockConnection = mockk<Connection>()
    private val mockStatement = mockk<PreparedStatement>()
    private val mockResultSet = mockk<ResultSet>()
    private val mockProvider = mockk<DatabaseConnectionProvider>()

    private val version = "1.21.4"

    @BeforeEach
    fun setUp() {
        CacheManager.invalidateAll()

        Database.setProvider(mockProvider)
        every { mockProvider.getConnection() } returns mockConnection
        every { mockConnection.prepareStatement(any()) } returns mockStatement
        every { mockConnection.close() } just Runs
        every { mockStatement.close() } just Runs
        every { mockStatement.setString(any(), any()) } just Runs
        every { mockStatement.executeQuery() } returns mockResultSet
        every { mockResultSet.close() } just Runs
    }

    @AfterEach
    fun tearDown() {
        Database.resetProvider()
        CacheManager.invalidateAll()
        unmockkAll()
    }

    // ── isStale: pure decision logic ─────────────────────────────────────

    @Test
    fun `isStale is true when the DB epoch is strictly after the cached build`() {
        val builtAt = Instant.parse("2026-01-01T00:00:00Z")
        val dbEpoch = builtAt.plusSeconds(1)

        assertTrue(GetItemSourceGraphForVersionStep.isStale(builtAt, dbEpoch))
    }

    @Test
    fun `isStale is false when the DB epoch equals the cached build`() {
        val builtAt = Instant.parse("2026-01-01T00:00:00Z")

        assertFalse(GetItemSourceGraphForVersionStep.isStale(builtAt, builtAt))
    }

    @Test
    fun `isStale is false when the DB epoch is before the cached build`() {
        val builtAt = Instant.parse("2026-01-01T00:00:00Z")
        val dbEpoch = builtAt.minusSeconds(1)

        assertFalse(GetItemSourceGraphForVersionStep.isStale(builtAt, dbEpoch))
    }

    @Test
    fun `isStale is false when the DB epoch is unknown`() {
        val builtAt = Instant.parse("2026-01-01T00:00:00Z")

        assertFalse(GetItemSourceGraphForVersionStep.isStale(builtAt, null))
    }

    // ── LoadVersionIngestionEpochStep: the underlying SELECT ─────────────

    @Test
    fun `LoadVersionIngestionEpochStep returns the stored completed_at for a completed row`() {
        val completedAt = Instant.parse("2026-06-01T12:00:00Z")
        every { mockResultSet.next() } returns true andThen false
        every { mockResultSet.getTimestamp("completed_at") } returns Timestamp.from(completedAt)

        val result = TestUtils.executeAndAssertSuccess(LoadVersionIngestionEpochStep, version)

        assertEquals(completedAt, result)
        verify { mockStatement.setString(1, version) }
    }

    @Test
    fun `LoadVersionIngestionEpochStep returns null when the version has no completed row`() {
        every { mockResultSet.next() } returns false

        val result = TestUtils.executeAndAssertSuccess(LoadVersionIngestionEpochStep, version)

        assertNull(result)
    }

    @Test
    fun `LoadVersionIngestionEpochStep returns null when completed_at is NULL`() {
        every { mockResultSet.next() } returns true andThen false
        every { mockResultSet.getTimestamp("completed_at") } returns null

        val result = TestUtils.executeAndAssertSuccess(LoadVersionIngestionEpochStep, version)

        assertNull(result)
    }

    @Test
    fun `LoadVersionIngestionEpochStep maps a connection failure to a DatabaseError`() {
        // What Hikari raises on pool exhaustion, rather than the SQLTimeoutException pgjdbc never
        // throws (MCO-347).
        every { mockProvider.getConnection() } throws SQLTransientConnectionException("down")

        val error = TestUtils.executeAndAssertFailure(LoadVersionIngestionEpochStep, version)

        assertIs<AppFailure.DatabaseError.ConnectionError>(error)
    }

    // ── currentEpoch: bounded by CacheManager.versionIngestionEpoch ──────

    @Test
    fun `currentEpoch queries the DB once and reuses the cached epoch on a second lookup`() {
        val completedAt = Instant.parse("2026-06-01T12:00:00Z")
        every { mockResultSet.next() } returns true andThen false
        every { mockResultSet.getTimestamp("completed_at") } returns Timestamp.from(completedAt)

        val first = runBlocking { GetItemSourceGraphForVersionStep.currentEpoch(version) }
        val second = runBlocking { GetItemSourceGraphForVersionStep.currentEpoch(version) }

        assertEquals(completedAt, first)
        assertEquals(completedAt, second)
        verify(exactly = 1) { mockStatement.executeQuery() }
        assertEquals(completedAt, CacheManager.versionIngestionEpoch.getIfPresent(version))
    }

    @Test
    fun `currentEpoch does not cache a null result, so an unignested version is re-checked next time`() {
        every { mockResultSet.next() } returns false

        val first = runBlocking { GetItemSourceGraphForVersionStep.currentEpoch(version) }
        val second = runBlocking { GetItemSourceGraphForVersionStep.currentEpoch(version) }

        assertNull(first)
        assertNull(second)
        verify(exactly = 2) { mockStatement.executeQuery() }
    }

    // ── process(): cache-hit freshness gate ──────────────────────────────

    @Test
    fun `process serves the cached graph without rebuilding when the DB epoch is not newer`() {
        val builtAt = Instant.now().minus(1, ChronoUnit.HOURS)
        val cachedGraph = ItemSourceGraph.builder().build()
        CacheManager.itemSourceGraph.put(version, CachedItemSourceGraph(cachedGraph, builtAt))

        // DB reports a completion from before the cached build → not stale.
        every { mockResultSet.next() } returns true andThen false
        every { mockResultSet.getTimestamp("completed_at") } returns Timestamp.from(builtAt.minusSeconds(60))

        val result = runBlocking { GetItemSourceGraphForVersionStep.process(version) }

        assertIs<Result.Success<ItemSourceGraph>>(result)
        assertSame(cachedGraph, result.value)
        // Only the epoch SELECT ran — no rebuild queries were issued.
        verify(exactly = 1) { mockStatement.executeQuery() }
    }

    @Test
    fun `process treats a missing ledger row as fresh and keeps serving the cache`() {
        val builtAt = Instant.now().minus(1, ChronoUnit.HOURS)
        val cachedGraph = ItemSourceGraph.builder().build()
        CacheManager.itemSourceGraph.put(version, CachedItemSourceGraph(cachedGraph, builtAt))

        every { mockResultSet.next() } returns false

        val result = runBlocking { GetItemSourceGraphForVersionStep.process(version) }

        assertIs<Result.Success<ItemSourceGraph>>(result)
        assertSame(cachedGraph, result.value)
    }

    // ── cached(): one load per version at a time (MCO-653) ───────────────

    private val sources = listOf(
        ResourceSource(
            ResourceSource.SourceType.LootTypes.ENTITY, "entities/zombie.json",
            producedItems = listOf(Item("minecraft:rotten_flesh", "Rotten Flesh") to ResourceQuantity.ItemQuantity(1)),
        )
    )

    /**
     * Replaces the three row queries with a load that suspends long enough for every caller to
     * arrive while it is still running — what the real one does on `Dispatchers.IO`.
     */
    private fun slowLoad(vararg results: Result<AppFailure.DatabaseError, List<ResourceSource>>) {
        mockkObject(LoadResourceSourcesForVersionStep)
        coEvery { LoadResourceSourcesForVersionStep.process(version) } coAnswers {
            delay(100)
            results.first()
        } andThenAnswer {
            results.getOrElse(1) { results.first() }
        }
    }

    private fun concurrently(callers: Int) = runBlocking {
        List(callers) { async(Dispatchers.Default) { GetItemSourceGraphForVersionStep.cached(version) } }.awaitAll()
    }

    @Test
    fun `concurrent callers on a cold cache share one load`() {
        slowLoad(Result.success(sources))
        // No ledger row: the freshly built graph counts as fresh.
        every { mockResultSet.next() } returns false

        val results = concurrently(8)

        coVerify(exactly = 1) { LoadResourceSourcesForVersionStep.process(version) }
        val first = assertIs<Result.Success<CachedItemSourceGraph>>(results.first()).value
        results.forEach { assertSame(first, assertIs<Result.Success<CachedItemSourceGraph>>(it).value) }
        assertSame(first, CacheManager.itemSourceGraph.getIfPresent(version))
    }

    @Test
    fun `concurrent callers on a stale entry share one rebuild`() {
        val builtAt = Instant.now().minus(1, ChronoUnit.HOURS)
        CacheManager.itemSourceGraph.put(version, CachedItemSourceGraph(ItemSourceGraph.builder().build(), builtAt))
        // A re-ingest completed after the cached build (MCO-252).
        CacheManager.versionIngestionEpoch.put(version, builtAt.plusSeconds(60))
        slowLoad(Result.success(sources))

        val results = concurrently(8)

        coVerify(exactly = 1) { LoadResourceSourcesForVersionStep.process(version) }
        val rebuilt = assertIs<Result.Success<CachedItemSourceGraph>>(results.first()).value
        assertTrue(rebuilt.builtAt.isAfter(builtAt))
        results.forEach { assertSame(rebuilt, assertIs<Result.Success<CachedItemSourceGraph>>(it).value) }
    }

    @Test
    fun `concurrent callers share a failed load, which is not cached, and the next caller loads again`() {
        slowLoad(Result.failure(AppFailure.DatabaseError.ConnectionError), Result.success(sources))
        every { mockResultSet.next() } returns false

        // Waiters take the leader's failure rather than each retrying it after the other.
        val failed = concurrently(8)
        failed.forEach { assertIs<Result.Failure<*>>(it) }
        coVerify(exactly = 1) { LoadResourceSourcesForVersionStep.process(version) }
        assertNull(CacheManager.itemSourceGraph.getIfPresent(version))

        val retried = runBlocking { GetItemSourceGraphForVersionStep.cached(version) }
        assertIs<Result.Success<CachedItemSourceGraph>>(retried)
        coVerify(exactly = 2) { LoadResourceSourcesForVersionStep.process(version) }
    }
}
