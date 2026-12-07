package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MCO-707's rules, on the numbers the MCO-608 canvas (direction B) draws. */
class ItemQuantityTest {

    private fun rounded(n: Long, stack: Int?) = Quantity(n, stack).rounded().toText()
    private fun exact(n: Long, stack: Int?) = Quantity(n, stack).exact().toText()

    @Test
    fun `a list row rounds up to its largest unit`() {
        assertEquals("172 sb", rounded(296_800, 64))
        assertEquals("21 st", rounded(1_281, 64))
        assertEquals("30 sb", rounded(51_527, 64))
    }

    @Test
    fun `prose spells the units out, singular and plural`() {
        assertEquals("172 shulker boxes", Quantity(296_800, 64).rounded().toProse())
        assertEquals("1 shulker box", Quantity(1_700, 64).rounded().toProse())
        assertEquals("21 stacks", Quantity(1_281, 64).rounded().toProse())
        assertEquals("1 stack", Quantity(64, 64).rounded().toProse())
        assertEquals("57", Quantity(57, 64).rounded().toProse())
        assertEquals("1,234", Quantity(1_234, 1).rounded().toProse())
    }

    @Test
    fun `below one stack the exact count shows`() {
        assertEquals("57", rounded(57, 64))
        assertEquals("0", rounded(0, 64))
        assertEquals("15", rounded(15, 16))
    }

    @Test
    fun `stacks follow the item`() {
        assertEquals("17 st", rounded(270, 16))
        assertEquals("stacks of 16", Quantity(270, 16).unitNote())
        // A banner box is 27 × 16.
        assertEquals("1 sb", rounded(432, 16))
        assertEquals("2 sb", rounded(433, 16))
        assertNull(Quantity(1_281, 64).unitNote())
        assertNull(Quantity(15, 16).unitNote(), "below a stack no unit is shown, so none is explained")
    }

    @Test
    fun `an item that doesn't stack is a plain count`() {
        assertEquals("147", rounded(147, 1))
        assertEquals("1,234", rounded(1_234, 1))
        assertEquals("1,234", exact(1_234, 1))
        assertNull(Quantity(147, 1).unitNote())
    }

    @Test
    fun `an unknown stack size is a plain count, never a guess at 64`() {
        assertEquals("296,800", rounded(296_800, null))
        assertEquals("296,800", exact(296_800, null))
    }

    @Test
    fun `the box boundary`() {
        assertEquals("1 sb", rounded(1_727, 64), "27 st is a full box, so it reads as the box")
        assertEquals("1 sb", rounded(1_728, 64))
        assertEquals("2 sb", rounded(1_729, 64))
        assertEquals("26 st", rounded(1_664, 64))
        assertEquals("1 sb", rounded(1_665, 64))
        assertEquals("1 st", rounded(64, 64))
        assertEquals("2 st", rounded(65, 64))
    }

    @Test
    fun `where you log the breakdown is exact, zero parts left out`() {
        assertEquals("29 sb 22 st 7", exact(51_527, 64))
        assertEquals("20 st 1", exact(1_281, 64))
        assertEquals("171 sb 20 st 32", exact(296_800, 64))
        assertEquals("1 sb", exact(1_728, 64))
        assertEquals("1 sb 5", exact(1_733, 64))
        assertEquals("57", exact(57, 64))
        assertEquals("0", exact(0, 64))
    }

    @Test
    fun `units are drawn muted after their figure`() {
        val html = createHTML().div { quantity(Quantity(51_527, 64).exact(), suffix = "left") }

        assertEquals(
            """<div><span class="quantity"><span class="quantity__n">29</span><span class="quantity__unit">sb</span> """ +
                """<span class="quantity__n">22</span><span class="quantity__unit">st</span> """ +
                """<span class="quantity__n">7</span> <span class="quantity__unit">left</span></span></div>""",
            html.trim(),
        )
        assertEquals("29sb 22st 7 left", html.replace(Regex("<[^>]+>"), "").trim())
    }

    @Test
    fun `every class the component emits has a rule in the stylesheet bundle`() {
        val bundle = StylesheetBundle.build().content
        val html = createHTML().div { quantity(Quantity(51_527, 64).exact(), suffix = "left") }
        val emitted = Regex("""class="([^"]+)"""").findAll(html).flatMap { it.groupValues[1].split(' ') }.toSet()

        assertEquals(setOf("quantity", "quantity__n", "quantity__unit"), emitted)
        for (cls in emitted) {
            assertTrue(Regex("""\.${Regex.escape(cls)}\b""").containsMatchIn(bundle), ".$cls has no rule in the bundle")
        }
    }
}
