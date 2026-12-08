package app.mcorg.pipeline.minecraftfiles

import app.mcorg.config.Database
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.test.postgres.DatabaseTestExtension
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.slf4j.LoggerFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Proves the ingestion advisory lock serialises overlapping runs (MCO-169). Each call opens its own
 * session, so the lock genuinely contends across connections.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class IngestionAdvisoryLockTest {

    /** Must match INGESTION_ADVISORY_LOCK_KEY in GetServerFilesPipeline.kt. */
    private val key = 7331L

    /**
     * The backend-pid pair the run logs (MCO-348).
     *
     * This establishes the *baseline*, and is honest about what it can prove: Testcontainers is a
     * direct connection, so of course one backend serves the whole run. The value is that the two
     * lines exist, carry a pid, and agree — which is what makes a production run's logs readable
     * as evidence. Every ingestion path is meant to run on Neon's direct endpoint; a production
     * run's own pids are what show it did.
     */
    @Test
    fun `logs the backend pid on acquire and release, and they agree on a direct connection`() {
        val logger = LoggerFactory.getLogger(
            "app.mcorg.pipeline.minecraftfiles.ServerFilesIngestion"
        ) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        logger.level = Level.INFO

        try {
            runBlocking { withIngestionLock { Result.success() } }

            val messages = appender.list.map { it.formattedMessage }
            val acquired = messages.singleOrNull { it.startsWith("Acquired ingestion advisory lock") }
            val released = messages.singleOrNull { it.startsWith("Released ingestion advisory lock") }

            assertTrue(acquired != null, "expected one acquire line, got: $messages")
            assertTrue(released != null, "expected one release line, got: $messages")

            val acquiredPid = Regex("backend pid (\\d+)").find(acquired!!)?.groupValues?.get(1)
            val releasedPid = Regex("backend pid (\\d+)").find(released!!)?.groupValues?.get(1)

            assertTrue(acquiredPid != null && acquiredPid.toInt() > 0, "acquire should name a pid: $acquired")
            assertEquals(acquiredPid, releasedPid, "one backend should hold the lock start to finish")

            // The mismatch warning is what production is being watched for; it must stay quiet here.
            assertTrue(
                messages.none { it.contains("changed backend mid-run") },
                "a direct connection must not report a backend swap: $messages",
            )
        } finally {
            logger.detachAppender(appender)
        }
    }

    @Test
    fun `runs the block and releases the lock when it is free`() {
        var count = 0
        val first = runBlocking { withIngestionLock { count++; Result.success() } }
        assertIs<Result.Success<*>>(first)
        assertEquals(1, count)

        // The lock was released, so a second run executes too.
        val second = runBlocking { withIngestionLock { count++; Result.success() } }
        assertIs<Result.Success<*>>(second)
        assertEquals(2, count)
    }

    @Test
    fun `skips the block and returns success when another session holds the lock`() {
        holdingLock {
            var ran = false
            val result = runBlocking { withIngestionLock { ran = true; Result.success() } }
            assertIs<Result.Success<*>>(result)
            assertFalse(ran, "block must not run while the lock is held by another session")
        }
    }

    @Test
    fun `the contention line names the session actually holding the lock`() {
        // MCO-348's whole purpose is that one run's logs answer "who holds 7331". The line used to
        // report `pg_backend_pid()` from the *acquire* query — this process's own backend, which by
        // definition is not the holder — so it printed a fresh meaningless number every run and an
        // operator had nothing to pg_terminate_backend.
        //
        // Asserts the pid matches the *other* session's, which is the only assertion that can tell
        // the two apart: any check that a pid is merely present passed before the fix too.
        val logger = LoggerFactory.getLogger(
            "app.mcorg.pipeline.minecraftfiles.ServerFilesIngestion"
        ) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        logger.level = Level.INFO

        try {
            holdingLock { holderPid ->
                runBlocking { withIngestionLock { Result.success() } }

                val skip = appender.list.map { it.formattedMessage }
                    .singleOrNull { it.startsWith("Another ingestion run is in progress") }
                assertTrue(skip != null, "expected a contention line, got: ${appender.list.map { it.formattedMessage }}")

                val loggedPid = Regex("backend pid (\\d+)").find(skip!!)?.groupValues?.get(1)?.toInt()
                assertEquals(holderPid, loggedPid, "the contention line must name the holder, not the asker: $skip")
            }
        } finally {
            logger.detachAppender(appender)
        }
    }

    @Test
    fun `releases the lock even when the block fails`() {
        val failed = runBlocking { withIngestionLock { Result.failure(AppFailure.ApiError.UnknownError) } }
        assertIs<Result.Failure<*>>(failed)

        // If the lock had leaked, this would be skipped; instead it must run.
        var ran = false
        val next = runBlocking { withIngestionLock { ran = true; Result.success() } }
        assertIs<Result.Success<*>>(next)
        assertTrue(ran, "lock must be freed on the failure path")
    }

    @Test
    fun `holds the lock for the duration of the block`() {
        var unavailableToOthersDuringBlock: Boolean? = null
        val result = runBlocking {
            withIngestionLock {
                unavailableToOthersDuringBlock = !tryLockOnNewSession()
                Result.success()
            }
        }
        assertIs<Result.Success<*>>(result)
        assertEquals(true, unavailableToOthersDuringBlock, "other sessions must not acquire the lock during the block")
        // And it is available again afterwards.
        assertTrue(tryLockOnNewSession(), "lock should be free once the block has finished")
    }

    /** Opens a fresh session, tries the lock, and closes (releasing it if acquired). */
    private fun tryLockOnNewSession(): Boolean =
        Database.getConnection().use { conn ->
            conn.prepareStatement("SELECT pg_try_advisory_lock(?)").use { stmt ->
                stmt.setLong(1, key)
                stmt.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
            }
        }

    /** Holds the lock on a dedicated session for the duration of [block], then releases it. */
    private fun holdingLock(block: (holderPid: Int) -> Unit) {
        val conn = Database.getConnection()
        try {
            val holderPid = conn.prepareStatement("SELECT pg_try_advisory_lock(?), pg_backend_pid()").use { stmt ->
                stmt.setLong(1, key)
                stmt.executeQuery().use { rs ->
                    assertTrue(rs.next() && rs.getBoolean(1), "precondition: should acquire the lock")
                    rs.getInt(2)
                }
            }
            block(holderPid)
        } finally {
            conn.prepareStatement("SELECT pg_advisory_unlock(?)").use { stmt ->
                stmt.setLong(1, key)
                stmt.execute()
            }
            conn.close()
        }
    }
}
