package app.mcorg.pipeline

import app.mcorg.config.Database
import app.mcorg.pipeline.failure.AppFailure
import com.zaxxer.hikari.pool.HikariPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.postgresql.util.PSQLException
import org.slf4j.LoggerFactory
import java.sql.*

private val logger = LoggerFactory.getLogger("DatabaseSteps")

/**
 * Logs a database failure without letting the driver's message into the log (MCO-339).
 *
 * PostgreSQL puts the offending *values* in the error: a unique violation carries a
 * `DETAIL: Key (email)=(someone@example.com) already exists` line, and `PSQLException.getMessage()`
 * concatenates that detail onto the primary message. For `api_token.token_hash` the same line is a
 * token hash. Passing the exception to the logger leaks it exactly as thoroughly as interpolating
 * the message, because the rendered stack trace begins with `getMessage()`.
 *
 * What survives is what you actually debug from — SQLState, constraint, table, routine — which is
 * enough to identify *which* constraint failed without recording *which row* failed it.
 *
 * Non-SQL exceptions (a mapper NPE, say) keep their stack trace: it carries code locations, not row
 * data. The cause chain is checked too, so a wrapper around a SQLException does not sneak through.
 *
 * The server fields come from the first [PSQLException] in the chain, not the first [SQLException]
 * (MCO-422). A failed `executeBatch` raises a `BatchUpdateException` that carries the SQLState but
 * no server error message — the `PSQLException` that has one is its cause. Reading the wrapper
 * logged `sqlState=23505` and silently dropped which constraint and table it was.
 */
private fun logDatabaseFailure(what: String, e: Exception) {
    val chain = generateSequence(e as Throwable?) { it.cause }
    val sqlCause = chain.filterIsInstance<SQLException>().firstOrNull()
    if (sqlCause == null) {
        logger.error(what, e)
        return
    }
    val server = chain.filterIsInstance<PSQLException>().firstOrNull()?.serverErrorMessage
    val description = buildString {
        append(sqlCause.javaClass.simpleName)
        append(" sqlState=").append(sqlCause.sqlState ?: "unknown")
        server?.constraint?.let { append(" constraint=").append(it) }
        server?.table?.let { append(" table=").append(it) }
        server?.routine?.let { append(" routine=").append(it) }
    }
    logger.error("{}: {} (message withheld — it can carry row values)", what, description)
}

/**
 * Runs one JDBC interaction off the caller's thread (MCO-551).
 *
 * JDBC blocks, and Ktor's Netty engine runs the application call on its call event-loop group,
 * which defaults to `availableProcessors()` threads — **one** on production's 1-vCPU Fly machine:
 * every request line in the production log carries `[eventLoopGroupProxy-4-1]`. Until this
 * helper existed every statement ran on that thread for its whole duration, so one slow query
 * stalled every other request, static assets included. Measured locally with the JVM pinned to a
 * single processor: a favicon that serves in 39ms took 9.4s while one `/worlds` request sat
 * behind a table lock. `Application.kt` now runs at least eight call threads (MCO-602); JDBC stays
 * off them all the same, since each one serves every connection pinned to it.
 *
 * `Dispatchers.IO` is the documented home for blocking calls. Its thread count (64) exceeding the
 * pool's ten connections is deliberate: a burst beyond the pool now queues on Hikari's
 * `connectionTimeout` on an IO thread, which is backpressure, rather than on the event loop,
 * which is an outage.
 *
 * Cancellation is rethrown, not mapped. A cancelled request is not a database failure; turning it
 * into one hid the cancellation and let the pipeline carry on after its caller was gone (the
 * same shape as the webhook-poller bug fixed under MCO-326).
 */
private suspend fun <S> jdbc(
    what: String,
    transactionConnection: TransactionConnection?,
    statements: Int = 1,
    block: (Connection) -> Result<AppFailure.DatabaseError, S>,
): Result<AppFailure.DatabaseError, S> {
    // The borrow is inside the timed span on purpose, so a pool wait and Hikari's validation query
    // show up as `db` time even though neither is a counted statement (MCO-635).
    val cost = currentRequestCost()
    val start = System.nanoTime()
    return withContext(Dispatchers.IO) {
        // A borrow that fails (pool timeout) sent nothing, so it is time without a statement.
        var borrowed = transactionConnection != null
        try {
            if (transactionConnection != null) {
                block(transactionConnection.connection)
            } else {
                Database.getConnection().use { borrowed = true; block(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logDatabaseFailure(what, e)
            Result.failure(mapDatabaseException(e))
        } finally {
            cost?.recordDb(if (borrowed) statements else 0, System.nanoTime() - start)
        }
    }
}

@Suppress("SqlSourceToSinkFlow")
object DatabaseSteps {
    fun <I, S> query(
        sql: SafeSQL,
        parameterSetter: (PreparedStatement, I) -> Unit = { _, _ -> },
        resultMapper: (ResultSet) -> S,
        transactionConnection: TransactionConnection? = null,
    ): Step<I, AppFailure.DatabaseError, S> {
        return object : Step<I, AppFailure.DatabaseError, S> {
            override suspend fun process(input: I): Result<AppFailure.DatabaseError, S> =
                jdbc("Could not execute query", transactionConnection) { conn ->
                    conn.prepareStatement(sql.query).use { statement ->
                        parameterSetter(statement, input)
                        statement.executeQuery().use { resultSet ->
                            try {
                                Result.success(resultMapper(resultSet))
                            } catch (e: SQLException) {
                                logDatabaseFailure("Error mapping result set", e)
                                Result.failure(AppFailure.DatabaseError.ResultMappingError)
                            }
                        }
                    }
                }
        }
    }

    fun <I> update(
        sql: SafeSQL,
        parameterSetter: (PreparedStatement, I) -> Unit,
        transactionConnection: TransactionConnection? = null,
    ): Step<I, AppFailure.DatabaseError, Int> {
        return object : Step<I, AppFailure.DatabaseError, Int> {
            override suspend fun process(input: I): Result<AppFailure.DatabaseError, Int> =
                jdbc("Could not execute update", transactionConnection) { conn ->
                    conn.prepareStatement(sql.query).use { statement ->
                        parameterSetter(statement, input)
                        if (sql.query.contains("RETURNING", ignoreCase = false)) {
                            statement.executeQuery().use { resultSet ->
                                if (resultSet.next()) {
                                    Result.success(resultSet.getInt(1))
                                } else {
                                    Result.failure(AppFailure.DatabaseError.NoIdReturned)
                                }
                            }
                        } else {
                            // For non-RETURNING queries, we just return the number of affected rows
                            Result.success(statement.executeUpdate())
                        }
                    }
                }
        }
    }

    fun <I> batchUpdate(
        sql: SafeSQL,
        parameterSetter: (PreparedStatement, I) -> Unit,
        chunkSize: Int = 500,
        transactionConnection: TransactionConnection? = null,
    ): Step<List<I>, AppFailure.DatabaseError, Unit> {
        return object : Step<List<I>, AppFailure.DatabaseError, Unit> {
            override suspend fun process(input: List<I>): Result<AppFailure.DatabaseError, Unit> =
                // One round trip per chunk; an empty input prepares a statement and sends nothing.
                jdbc("Could not execute batch update", transactionConnection, statements = (input.size + chunkSize - 1) / chunkSize) { conn ->
                    conn.prepareStatement(sql.query).use { statement ->
                        input.chunked(chunkSize).forEach { chunk ->
                            statement.clearBatch()
                            chunk.forEach { item ->
                                parameterSetter(statement, item)
                                statement.addBatch()
                            }
                            val results = statement.executeBatch()
                            val successCount = results.count { it > 0 }
                            if (successCount != chunk.size) {
                                logger.warn("Expected to affect ${chunk.size} rows, but only $successCount were affected.")
                            }
                        }
                        Result.success<AppFailure.DatabaseError>()
                    }
                }
        }
    }

    /**
     * Runs [step] inside one transaction. The inner step must thread the [TransactionConnection]
     * into every `DatabaseSteps` call it makes: a call without it opens its own pooled connection
     * and silently runs *outside* the transaction. As of MCO-551 all sixteen inner calls in the
     * tree pass it — keep it that way.
     */
    fun <I, S> transaction(
        step: (connection: TransactionConnection) -> Step<I, AppFailure.DatabaseError, S>
    ): Step<I, AppFailure.DatabaseError, S> {
        return object : Step<I, AppFailure.DatabaseError, S> {
            override suspend fun process(input: I): Result<AppFailure.DatabaseError, S> = withContext(Dispatchers.IO) {
                // The inner statements record themselves through `jdbc`; this records the borrow
                // and the commit or rollback, which is a round trip of its own (MCO-635).
                val cost = currentRequestCost()
                try {
                    val borrowStart = System.nanoTime()
                    Database.getConnection().use { connection ->
                        connection.autoCommit = false
                        cost?.recordDb(0, System.nanoTime() - borrowStart)
                        val tx = TransactionConnection(connection)
                        val result = try {
                            step(tx).process(input)
                        } catch (e: Exception) {
                            endTransaction(cost) { rollbackQuietly(connection) }
                            throw e
                        }
                        endTransaction(cost) {
                            when (result) {
                                is Result.Success -> connection.commit()
                                is Result.Failure -> rollbackQuietly(connection)
                            }
                        }
                        result.also { if (it is Result.Success) tx.committed() }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logDatabaseFailure("Could not execute transaction", e)
                    Result.failure(mapDatabaseException(e))
                }
            }
        }
    }

    /** Records a commit or rollback as one statement, also when it throws (MCO-635). */
    private inline fun endTransaction(cost: RequestCost?, end: () -> Unit) {
        val start = System.nanoTime()
        try {
            end()
        } finally {
            cost?.recordDb(1, System.nanoTime() - start)
        }
    }

    /**
     * Rolls back without letting a failed rollback replace the failure that caused it (MCO-422).
     *
     * A connection killed mid-transaction (socketTimeout, a Neon backend restart) fails the
     * rollback too, with 08003. Letting that propagate reported "the connection is gone" in place
     * of the constraint violation or mapper bug the transaction actually hit. Nothing is left
     * half-written by swallowing it: `use` hands the connection back to Hikari, which rolls back a
     * connection returned with uncommitted work and evicts one that raised a class-08 SQLState.
     *
     * Logged on its own line rather than attached with `addSuppressed`: when the original is a
     * non-SQL exception, `logDatabaseFailure` prints its stack trace, and a suppressed driver
     * exception's message would ride along unredacted.
     */
    private fun rollbackQuietly(connection: Connection) {
        try {
            connection.rollback()
        } catch (e: Exception) {
            logDatabaseFailure("Could not roll back transaction", e)
        }
    }
}

/**
 * Maps a driver exception to a [AppFailure.DatabaseError] by **SQLState**, not by exception class
 * (MCO-347).
 *
 * The previous mapping branched on `SQLTimeoutException`, `SQLSyntaxErrorException` and
 * `SQLIntegrityConstraintViolationException`. pgjdbc does not use the JDBC4 subclass hierarchy —
 * it raises a plain `PSQLException` for all of them — so those three branches were unreachable and
 * everything except a unique violation became `UnknownError`. Verified against a real PostgreSQL
 * in `DatabaseErrorMappingIT`, which failed 6 of 7 before this change.
 *
 * SQLState is the right key precisely because it is the driver-independent part: the codes are
 * specified by SQL and by PostgreSQL's documented error table, and they do not depend on which
 * exception class a driver author happened to pick.
 */
internal fun mapDatabaseException(e: Throwable): AppFailure.DatabaseError {
    // Hikari raises SQLTransientConnectionException when the pool times out handing over a
    // connection. It is a *sibling* of SQLTimeoutException, not a subtype, so the old
    // `is SQLTimeoutException` branch never caught it — meaning pool exhaustion, the single most
    // likely production database failure, reported as UnknownError.
    val chain = generateSequence(e) { it.cause }
    if (chain.any { it is SQLTransientConnectionException || it is HikariPool.PoolInitializationException }) {
        return AppFailure.DatabaseError.ConnectionError
    }

    val sqlState = chain.filterIsInstance<SQLException>().firstOrNull()?.sqlState
        ?: return AppFailure.DatabaseError.UnknownError

    return when {
        // Class 23 — integrity constraint violation: unique (23505), foreign key (23503),
        // not null (23502), check (23514), exclusion (23P01).
        sqlState.startsWith("23") -> AppFailure.DatabaseError.IntegrityConstraintError

        // Class 42 — syntax error or access rule violation: malformed SQL, unknown column or
        // table, wrong argument types. Always a bug in our SQL rather than in the data.
        sqlState.startsWith("42") -> AppFailure.DatabaseError.StatementError

        // Class 08 — connection exception, and class 53 — insufficient server resources
        // (out of memory, too many connections, disk full). Both mean "not this connection's
        // fault, and retrying later may work".
        sqlState.startsWith("08") -> AppFailure.DatabaseError.ConnectionError
        sqlState.startsWith("53") -> AppFailure.DatabaseError.ConnectionError

        // 57014 — query cancelled, which is what both statement_timeout and JDBC queryTimeout
        // produce. Reported as a statement problem because that is what it is: this query was too
        // slow. The connection itself is healthy and goes straight back to the pool, which is the
        // entire point of setting those timeouts.
        //
        // Kept ahead of the class-57 rule below, which would otherwise swallow it.
        sqlState == "57014" -> AppFailure.DatabaseError.StatementError

        // Class 40 — serialization failure (40001) and deadlock detected (40P01). These are the
        // canonical *retryable* errors: nothing is wrong with the statement or the connection, two
        // transactions simply collided and one was chosen as the victim. Not hypothetical here —
        // the webhook outbox claim (V2_59_0) and the ingestion cascade delete are both shapes that
        // deadlock under concurrency, and before this they reported UnknownError, indistinguishable
        // from a mapper bug.
        //
        // Mapped to ConnectionError rather than a variant of their own because that is the closest
        // existing "transient, try again later" signal. A dedicated TransientError would be more
        // honest; it is not worth widening the sealed hierarchy in this branch.
        sqlState.startsWith("40") -> AppFailure.DatabaseError.ConnectionError

        // Rest of class 57 — operator intervention: admin_shutdown (57P01), cannot_connect_now
        // (57P03), crash_shutdown (57P02). This is exactly what a Neon compute emits when it
        // suspends or restarts a backend, which with autosuspend at 300s is a routine event rather
        // than an incident. The connection is gone; a new one will work.
        sqlState.startsWith("57") -> AppFailure.DatabaseError.ConnectionError

        else -> AppFailure.DatabaseError.UnknownError
    }
}

data class TransactionConnection(val connection: Connection) {
    private val afterCommit = mutableListOf<() -> Unit>()

    /**
     * Runs [action] once the transaction has committed, and not at all if it rolls back (MCO-818).
     * For a cache entry about a row the transaction writes: dropped before the commit, a read in
     * between would cache the uncommitted-over value again, and nothing would drop it a second time.
     *
     * Only [DatabaseSteps.transaction] runs these. The ingestion builds its own connection and never
     * does, which is fine for what it writes.
     */
    fun afterCommit(action: () -> Unit) {
        afterCommit += action
    }

    /** A hook that throws is logged, never reported as the transaction failing: it has committed. */
    internal fun committed() = afterCommit.forEach { action ->
        try {
            action()
        } catch (e: Exception) {
            logger.warn("An after-commit action failed: {}", e.javaClass.simpleName)
        }
    }
}
