package app.mcorg

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** MCO-602: production's one vCPU must not mean one call thread. */
class CallThreadsTest {

    @Test
    fun `one or two processors still get eight call threads`() {
        assertEquals(8, callThreadsFor(1))
        assertEquals(8, callThreadsFor(2))
    }

    @Test
    fun `more processors than eight keep Ktor's one per processor`() {
        assertEquals(16, callThreadsFor(16))
    }
}
