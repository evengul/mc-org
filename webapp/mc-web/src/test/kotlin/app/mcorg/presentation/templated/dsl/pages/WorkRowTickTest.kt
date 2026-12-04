package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The work row's tick box is a toggle: on an open line it logs what is left, and on a done line it
 * takes the line back to nothing, the way the small-job chip does.
 *
 * It used to send "what is left" either way, which on a done line is 0, and the progress endpoint
 * refuses a zero delta ("Amount must be one of: any non-zero integer"). Unticking failed while
 * Reopen, which goes through the stepper, worked.
 */
class WorkRowTickTest {

    private val iron = "minecraft:iron_ingot"

    @Test
    fun `ticking an open line logs what is left`() {
        assertEquals(472, tickAmount(have = 40))
    }

    @Test
    fun `unticking a done line takes it back to zero, never sending a zero delta`() {
        assertEquals(-512, tickAmount(have = 512))
    }

    @Test
    fun `a done line opened again offers no Mark line done, which would log nothing`() {
        val html = createHTML().div { workRowStrip(1, 2, workRowStateOf(ironActivity(), mapOf(iron to 512), stackSizes = StackSizes.UNKNOWN)) }
        assertFalse(html.contains("Mark line done"), html)
    }

    @Test
    fun `an open line in the strip still marks done by logging what is left`() {
        val html = createHTML().div { workRowStrip(1, 2, workRowStateOf(ironActivity(), mapOf(iron to 40), stackSizes = StackSizes.UNKNOWN)) }
        assertContains(html, "Mark line done")
        assertContains(html, "&quot;amount&quot;: 472")
    }

    @Test
    fun `the row says the number is what is left`() {
        val done = createHTML().div { workRowCollapsed(1, 2, workRowStateOf(ironActivity(), mapOf(iron to 512), stackSizes = StackSizes.UNKNOWN)) }
        val open = createHTML().div { workRowCollapsed(1, 2, workRowStateOf(ironActivity(), mapOf(iron to 40), stackSizes = StackSizes.UNKNOWN)) }
        assertContains(done, ">0</span></span><span class=\"work-row__of\">left of <span class=\"quantity\"><span class=\"quantity__n\">512<")
        assertContains(open, ">472</span></span><span class=\"work-row__of\">left of <span class=\"quantity\"><span class=\"quantity__n\">512<")
    }

    @Test
    fun `nothing gathered shows the figure alone, since the need would only repeat it`() {
        val html = createHTML().div { workRowCollapsed(1, 2, workRowStateOf(ironActivity(), emptyMap(), stackSizes = StackSizes.UNKNOWN)) }
        assertContains(html, ">512</span></span></span>")
        assertFalse(html.contains("work-row__of"), html)
    }

    private fun tickAmount(have: Int): Int {
        val html = createHTML().div {
            workRowCollapsed(1, 2, workRowStateOf(ironActivity(), mapOf(iron to have), stackSizes = StackSizes.UNKNOWN))
        }
        val tick = Regex("""<button[^>]*class="work-row__tick[^"]*"[^>]*>""").find(html)?.value
            ?: error("no tick box in $html")
        val vals = Regex("""hx-vals="([^"]*)"""").find(tick)?.groupValues?.get(1)?.replace("&quot;", "\"")
            ?: error("the tick sends nothing: $tick")
        return Regex(""""amount": (-?\d+)""").find(vals)?.groupValues?.get(1)?.toInt()
            ?: error("no amount in $vals")
    }

    private fun ironActivity() = GatheringPlan(
        nodes = mapOf(
            iron to PlanNode(
                item = Item(iron, "Iron Ingot"), quantity = 512, crafts = 512, leftover = 0,
                status = PlanNodeStatus.RAW_GATHER,
                source = SourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/iron_ore.json"),
            )
        ),
        targets = listOf(PlanTarget(Item(iron, "Iron Ingot"), 512)),
    ).activityList.single()
}
