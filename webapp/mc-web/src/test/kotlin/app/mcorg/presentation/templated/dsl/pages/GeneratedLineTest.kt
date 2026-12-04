package app.mcorg.presentation.templated.dsl.pages

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GeneratedLineTest {

    @Test
    fun `with orderings set by hand the rest are the other ones`() {
        assertEquals(
            "The other 113 orderings come from farm output.",
            generatedLine(113, canAdd = true, none = false),
        )
        assertEquals("The other ordering comes from farm output.", generatedLine(1, canAdd = true, none = false))
    }

    @Test
    fun `with nothing set by hand there is no other to refer to`() {
        val line = generatedLine(113, canAdd = false, none = true)!!
        assertEquals("Nothing is set by hand. 113 orderings come from farm output.", line)
        assertEquals(
            "Nothing is set by hand. One ordering comes from farm output.",
            generatedLine(1, canAdd = false, none = true),
        )
    }

    @Test
    fun `nothing at all says nothing`() {
        assertNull(generatedLine(0, canAdd = true, none = false))
    }
}
