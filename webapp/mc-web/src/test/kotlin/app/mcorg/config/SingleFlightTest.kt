package app.mcorg.config

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals

class SingleFlightTest {

    @Test
    fun `callers arriving during a load share it`() = runBlocking {
        val flight = SingleFlight<String>()
        val loads = AtomicInteger()

        val results = List(8) {
            async(Dispatchers.Default) { flight.once("k") { loads.incrementAndGet().also { delay(100) } } }
        }.awaitAll()

        assertEquals(1, loads.get())
        assertEquals(List(8) { 1 }, results)
    }

    @Test
    fun `a load that throws is rethrown to its waiters, and the next caller loads again`() = runBlocking {
        val flight = SingleFlight<String>()
        val loads = AtomicInteger()

        val failed = List(4) {
            async(Dispatchers.Default) {
                runCatching { flight.once("k") { loads.incrementAndGet(); delay(100); error("down") } }
            }
        }.awaitAll()

        failed.forEach { assertThrows<IllegalStateException> { it.getOrThrow() } }
        assertEquals(1, loads.get())
        assertEquals("up", flight.once("k") { loads.incrementAndGet(); "up" })
        assertEquals(2, loads.get())
    }

    @Test
    fun `a waiter takes over when the leader is cancelled`() = runBlocking {
        val flight = SingleFlight<String>()
        val leaderStarted = CompletableDeferred<Unit>()
        val leader = launch(Dispatchers.Default) {
            flight.once("k") { leaderStarted.complete(Unit); delay(10_000); "leader" }
        }
        leaderStarted.await()
        val waiter = async(Dispatchers.Default) { flight.once("k") { "waiter" } }
        yield()
        delay(50)

        leader.cancel()

        assertEquals("waiter", waiter.await())
    }
}
