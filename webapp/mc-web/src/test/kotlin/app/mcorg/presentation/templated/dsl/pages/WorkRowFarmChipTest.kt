package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.minecraft.StackSizes
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * MCO-753: a line inside a farm's Collect block drew its source chip as a bare arrow, an empty
 * pill beside Gather and Craft rows that say "Break block" or "Crafting". The block's heading
 * names the farm, so the chip says what it does instead.
 */
class WorkRowFarmChipTest {

    private val iron = "minecraft:iron_ingot"

    private fun state(farmRole: FarmLineRole?) =
        workRowStateOf(completedActivity(iron, "Iron Ingot", 512), emptyMap(), stackSizes = StackSizes.UNKNOWN)
            .copy(farmRole = farmRole)

    private fun method(html: String): String? =
        Regex("""<span class="work-row__method">([^<]*)</span>""").find(html)?.groupValues?.get(1)

    @Test
    fun `a line inside a farm block labels its source chip`() {
        val html = createHTML().div { workRowCollapsed(1, 2, state(FarmLineRole())) }

        assertContains(html, "work-row__source")
        assertEquals(FARM_LINE_SWITCH_LABEL, method(html), html)
    }

    @Test
    fun `a line outside a farm block still names its source`() {
        val html = createHTML().div { workRowCollapsed(1, 2, state(null)) }

        assertEquals("Manual", method(html), html)
    }
}
