package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.minecraft.StackSizes
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * MCO-707 on the work row, on the canvas's numbers: a list row says how much to fill, rounded up;
 * the open row (the strip) is exact; the chip is rounded like the row.
 */
class WorkRowQuantityTest {

    private val stacks = StackSizes(
        mapOf("minecraft:iron_nugget" to 64, "minecraft:packed_ice" to 64, "minecraft:white_banner" to 16),
    )

    private fun state(itemId: String, name: String, need: Long, have: Int = 0) =
        workRowStateOf(completedActivity(itemId, name, need), mapOf(itemId to have), stackSizes = stacks)

    /** The text of the first element carrying [cls], tags stripped. */
    private fun textOf(html: String, cls: String): String? =
        Regex("""<span class="[^"]*\b$cls\b[^"]*">((?:(?!</span></span>).)*</span>|[^<]*)</span>""")
            .find(html)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")

    @Test
    fun `a list row rounds up to boxes`() {
        val html = createHTML().div { workRowCollapsed(1, 2, state("minecraft:iron_nugget", "Iron Nugget (Item)", 296_800)) }

        assertEquals("172sb", textOf(html, "work-row__left"), html)
        assertFalse(html.contains("work-row__of"), "nothing gathered, so no need beside it: $html")
    }

    @Test
    fun `once something is gathered the need appears, rounded the same way`() {
        val html = createHTML().div { workRowCollapsed(1, 2, state("minecraft:packed_ice", "Packed Ice (Block)", 2_281, have = 1_000)) }

        assertEquals("21st", textOf(html, "work-row__left"), html)
        assertContains(html, """<span class="work-row__of">left of 2 sb</span>""")
    }

    @Test
    fun `stacks that are not 64 say so`() {
        val html = createHTML().div { workRowCollapsed(1, 2, state("minecraft:white_banner", "White Banner (Block)", 270)) }

        assertEquals("17st", textOf(html, "work-row__left"), html)
        assertContains(html, """<span class="work-row__of">stacks of 16</span>""")
    }

    @Test
    fun `an item with no known stack size is a plain count`() {
        val html = createHTML().div { workRowCollapsed(1, 2, state("minecraft:white_shulker_box", "White Shulker Box (Block)", 147)) }

        assertEquals("147", textOf(html, "work-row__left"), html)
    }

    @Test
    fun `the open row is exact, with the plain count beside it`() {
        val html = createHTML().div { workRowStrip(1, 2, state("minecraft:packed_ice", "Packed Ice (Block)", 2_281, have = 1_000)) }

        assertEquals("20st 1 left", textOf(html, "work-strip__remaining"), html)
        assertContains(html, """<span class="work-strip__unit">1,281 left of 2,281 items</span>""")
    }

    @Test
    fun `a finished line opened again says none is left, not that none is gathered`() {
        val html = createHTML().div { workRowStrip(1, 2, state("minecraft:packed_ice", "Packed Ice (Block)", 2_281, have = 2_281)) }

        assertContains(html, """<span class="work-strip__unit">0 left of 2,281 items</span>""")
    }

    @Test
    fun `an untouched open row says nothing is gathered yet`() {
        val html = createHTML().div { workRowStrip(1, 2, state("minecraft:iron_nugget", "Iron Nugget (Item)", 51_527)) }

        assertEquals("29sb 22st 7 left", textOf(html, "work-strip__remaining"), html)
        assertContains(html, """<span class="work-strip__unit">51,527 items · nothing gathered yet</span>""")
    }

    @Test
    fun `a small-job chip is rounded like the row`() {
        val html = smallJobChipHtml(1, 2, state("minecraft:packed_ice", "Packed Ice (Block)", 320))

        assertContains(html, """<span class="small-job__count"><span class="quantity"><span class="quantity__n">5</span><span class="quantity__unit">st</span></span></span>""")
    }
}
