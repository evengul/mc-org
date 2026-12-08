package app.mcorg.config

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs a suspending cache fill once per key at a time; callers that arrive while it runs wait for
 * it and get its result (MCO-653).
 *
 * Caffeine's `cache.get(key) { ... }` is single-flight already, but its loader blocks a thread,
 * and the loads this guards suspend on database calls.
 *
 * Waiters share the outcome, a failed `Result` included, instead of queueing to retry one after
 * another: a load that fails by timing out would otherwise make the n-th waiter wait n timeouts.
 * Nothing is remembered once a load finishes, so the next caller after a failure loads again.
 *
 * A leader that is cancelled (its request went away) hands nothing on: a waiter that is still
 * active takes over and loads itself.
 */
class SingleFlight<K : Any> {
    private val inFlight = ConcurrentHashMap<K, CompletableDeferred<Any?>>()

    suspend fun <T> once(key: K, load: suspend () -> T): T {
        while (true) {
            val mine = CompletableDeferred<Any?>()
            val running = inFlight.putIfAbsent(key, mine)
            if (running == null) {
                try {
                    return load().also { mine.complete(it) }
                } catch (e: Throwable) {
                    mine.completeExceptionally(e)
                    throw e
                } finally {
                    inFlight.remove(key, mine)
                }
            }
            try {
                @Suppress("UNCHECKED_CAST")
                return running.await() as T
            } catch (e: CancellationException) {
                // Rethrows when this caller is the one cancelled; otherwise the leader was, so loop.
                currentCoroutineContext().ensureActive()
            }
        }
    }
}
