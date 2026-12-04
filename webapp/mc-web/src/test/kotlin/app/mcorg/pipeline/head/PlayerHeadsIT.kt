package app.mcorg.pipeline.head

import app.mcorg.domain.model.user.MinecraftProfile
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The skin URL sign-in records, and the lazily made head in front of the texture host. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class PlayerHeadsIT : WithUser() {
    private val t0 = Instant.parse("2026-12-01T12:00:00Z")
    private val skinA = "http://textures.minecraft.net/texture/aaa"
    private val skinB = "http://textures.minecraft.net/texture/bbb"

    private class Fetcher(var answer: ByteArray?, val delayMs: Long = 0) : Step<String, AppFailure, ByteArray> {
        val calls = AtomicInteger()
        val urls = mutableListOf<String>()
        override suspend fun process(input: String): Result<AppFailure, ByteArray> {
            calls.incrementAndGet()
            if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
            urls += input
            return answer?.let { Result.success(it) } ?: Result.failure(AppFailure.ApiError.UnknownError)
        }
    }

    private var now = t0
    private fun heads(fetcher: Fetcher, budget: FetchBudget = FetchBudget(1000, Duration.ofMinutes(1))) =
        PlayerHeads(fetcher, { now }, budget)

    private fun headFor(heads: PlayerHeads, uuid: String) =
        runBlocking { heads.headFor(uuid) }.let { (it as Result.Success).value }

    /** A player who signed in with [skin] (null: with no skin). */
    private fun player(skin: String?): String {
        val p = createExtraUser()
        record(p.uuid, skin)
        return p.uuid
    }

    private fun record(uuid: String, skin: String?) {
        val result = runBlocking { RecordSkinUrlStep.process(MinecraftProfile(uuid, "x", skinUrl = skin)) }
        assertIs<Result.Success<Unit>>(result)
    }

    @Test
    fun `a player who signed in with no skin has no head and nothing is fetched`() {
        val fetcher = Fetcher(byteArrayOf(1))
        assertNull(headFor(heads(fetcher), player(null)))
        assertEquals(0, fetcher.calls.get())
    }

    @Test
    fun `the first view fetches the recorded skin and stores the head`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1, 2, 3))
        val uuid = player(skinA)

        val head = assertNotNull(headFor(heads(fetcher), uuid))

        assertContentEquals(byteArrayOf(1, 2, 3), head.png)
        assertEquals(listOf(skinA), fetcher.urls)
    }

    @Test
    fun `a head made from the current skin is never fetched again, however old`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1))
        val heads = heads(fetcher)
        val uuid = player(skinA)
        headFor(heads, uuid)

        now = t0.plus(Duration.ofDays(90))
        assertContentEquals(byteArrayOf(1), headFor(heads, uuid)?.png)
        record(uuid, skinA) // another sign-in, same skin
        assertContentEquals(byteArrayOf(1), headFor(heads, uuid)?.png)

        assertEquals(1, fetcher.calls.get())
    }

    @Test
    fun `a changed skin url makes a new head on the next view`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1))
        val heads = heads(fetcher)
        val uuid = player(skinA)
        headFor(heads, uuid)

        record(uuid, skinB)
        fetcher.answer = byteArrayOf(2)
        val head = assertNotNull(headFor(heads, uuid))

        assertContentEquals(byteArrayOf(2), head.png)
        assertEquals(listOf(skinA, skinB), fetcher.urls)
        assertNotNull(head.version.takeIf { it == "bbb" })
    }

    @Test
    fun `a failed fetch is no head and is not retried within the hour`() {
        now = t0
        val fetcher = Fetcher(null)
        val heads = heads(fetcher)
        val uuid = player(skinA)

        assertNull(headFor(heads, uuid))
        now = t0.plus(Duration.ofMinutes(59))
        assertNull(headFor(heads, uuid))
        assertEquals(1, fetcher.calls.get(), "a page view per minute must not be an outbound call per minute")

        now = t0.plus(Duration.ofMinutes(61))
        fetcher.answer = byteArrayOf(5)
        assertContentEquals(byteArrayOf(5), headFor(heads, uuid)?.png)
        assertEquals(2, fetcher.calls.get())
    }

    @Test
    fun `a failed fetch of a new skin keeps the head the player already has`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1))
        val heads = heads(fetcher)
        val uuid = player(skinA)
        headFor(heads, uuid)

        record(uuid, skinB)
        fetcher.answer = null
        assertContentEquals(byteArrayOf(1), headFor(heads, uuid)?.png)
        assertContentEquals(byteArrayOf(1), headFor(heads, uuid)?.png)
        assertEquals(2, fetcher.calls.get(), "the failure is remembered")
    }

    @Test
    fun `a new skin url clears a remembered failure`() {
        now = t0
        val fetcher = Fetcher(null)
        val heads = heads(fetcher)
        val uuid = player(skinA)
        assertNull(headFor(heads, uuid))

        record(uuid, skinB)
        fetcher.answer = byteArrayOf(7)
        assertContentEquals(byteArrayOf(7), headFor(heads, uuid)?.png)
    }

    @Test
    fun `signing in again without a skin removes the head`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1))
        val heads = heads(fetcher)
        val uuid = player(skinA)
        headFor(heads, uuid)

        record(uuid, null)

        assertNull(headFor(heads, uuid))
    }

    @Test
    fun `when the global budget is spent nothing is fetched and nothing is remembered`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1))
        val heads = heads(fetcher, FetchBudget(limit = 1, window = Duration.ofMinutes(2)))
        val first = player(skinA)
        val second = player(skinA)

        assertNotNull(headFor(heads, first))
        assertNull(headFor(heads, second))
        assertEquals(1, fetcher.calls.get())

        now = t0.plus(Duration.ofMinutes(3))
        assertNotNull(headFor(heads, second))
        assertEquals(2, fetcher.calls.get())
    }

    @Test
    fun `two views of one player at once make one fetch`() {
        now = t0
        val fetcher = Fetcher(byteArrayOf(1), delayMs = 200)
        val heads = heads(fetcher)
        val uuid = player(skinA)

        val results = runBlocking {
            coroutineScope {
            listOf(
                async(Dispatchers.Default) { heads.headFor(uuid) },
                async(Dispatchers.Default) { heads.headFor(uuid) },
            ).map { it.await() }
            }
        }

        assertEquals(1, fetcher.calls.get())
        results.forEach { assertNotNull((it as Result.Success).value) }
    }
}
