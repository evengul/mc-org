package app.mcorg.pipeline

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * What one request spent its time on, split the way the speed work needs it (MCO-635): SQL
 * statements and the time spent on them, plan derivations and the engine time inside them, and
 * rendering. Read by the inbound log line for every request and by the `Server-Timing` header on
 * the routes that opt in (`ServerTiming` plugin).
 *
 * It rides in the request's coroutine context, so `DatabaseSteps` and the planner record into it
 * without a parameter threaded through every step. Work launched into another scope (the event
 * bus, webhook delivery) does not inherit it and is not charged to the request, which is right:
 * the request does not wait for it.
 *
 * **Statements are what the client sent, not every round trip.** Hikari validates a connection idle
 * for over 500 ms with `SELECT 1` on borrow, and a new connection runs `connectionInitSql`; neither
 * passes through `DatabaseSteps`, so neither is counted. Their time is in [dbNanos] all the same,
 * because the borrow is timed with the statement. A `transaction`'s commit is counted.
 *
 * The time fields are sums. Once reads run concurrently, `db` can exceed the request's wall time;
 * that is the cost in connection-time, which is what the pool runs out of. `derive` subtracts every
 * statement the request records while the engine runs, so it is exact only while nothing else in
 * the request reads at the same time as a derivation.
 */
class RequestCost : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RequestCost>

    val startNanos: Long = System.nanoTime()

    private val statementCount = AtomicInteger()
    private val dbTime = AtomicLong()
    private val derivationCount = AtomicInteger()
    private val engineTime = AtomicLong()

    /** When the last database call or engine run finished; [startNanos] until one has. */
    private val lastWorkEnd = AtomicLong(startNanos)

    val statements: Int get() = statementCount.get()
    val dbNanos: Long get() = dbTime.get()
    val derivations: Int get() = derivationCount.get()
    val deriveNanos: Long get() = engineTime.get()

    fun recordDb(statements: Int, nanos: Long) {
        statementCount.addAndGet(statements)
        dbTime.addAndGet(nanos)
        lastWorkEnd.accumulateAndGet(System.nanoTime(), ::maxOf)
    }

    fun recordDerivation() {
        derivationCount.incrementAndGet()
    }

    /**
     * Runs [block] and charges its time to `derive`, less any database time recorded while it ran:
     * a cold graph build loads its sources through `DatabaseSteps`, and that time is already `db`.
     */
    suspend fun <T> engine(block: suspend () -> T): T {
        val start = System.nanoTime()
        val dbBefore = dbTime.get()
        try {
            return block()
        } finally {
            val end = System.nanoTime()
            engineTime.addAndGet((end - start - (dbTime.get() - dbBefore)).coerceAtLeast(0))
            lastWorkEnd.accumulateAndGet(end, ::maxOf)
        }
    }

    /**
     * Time from the last database call or engine run to [now]: building the HTML, plus whatever
     * mapping follows the last read. Measured as a tail rather than marked in each handler, so it
     * means the same on every route; the project page, for one, renders outside `handlePipeline`.
     * A template that queried the database while rendering would show up as `db`, not here.
     */
    fun renderNanos(now: Long = System.nanoTime()): Long = (now - lastWorkEnd.get()).coerceAtLeast(0)
}

/** The current request's [RequestCost], or null outside a request (CLI, background jobs, tests). */
suspend fun currentRequestCost(): RequestCost? = coroutineContext[RequestCost]

/** [RequestCost.engine] when there is a request to charge, otherwise just [block]. */
suspend fun <T> chargeEngine(block: suspend () -> T): T {
    val cost = currentRequestCost() ?: return block()
    return cost.engine(block)
}
