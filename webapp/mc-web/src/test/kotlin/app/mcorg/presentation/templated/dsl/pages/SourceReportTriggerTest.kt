package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import app.mcorg.pipeline.minecraft.StackSizes
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

/**
 * MCO-249: "Report a wrong source" in a work row's Log strip opens on the line's own item.
 *
 * A line that is not a target (iron nuggets inside a hopper's chain) is reported through the chain
 * of the first target that uses it, so without the `node` the form opened on that target instead:
 * found in the running app, reporting Iron Nugget's line offered "Hopper" as the step.
 */
class SourceReportTriggerTest {

    private val iron = "minecraft:iron_ingot"

    @Test
    fun `the strip's report names the line's own item as the step`() {
        val html = createHTML().div { workRowStrip(1, 2, workRowStateOf(ironActivity(), emptyMap(), stackSizes = StackSizes.UNKNOWN)) }
        assertContains(html, "/worlds/1/projects/2/plan/chain/minecraft%3Airon_ingot/report?node=minecraft%3Airon_ingot")
    }

    @Test
    fun `a collapsed row has no report button`() {
        val html = createHTML().div { workRowCollapsed(1, 2, workRowStateOf(ironActivity(), emptyMap(), stackSizes = StackSizes.UNKNOWN)) }
        assertFalse(html.contains("Report a wrong source"), html)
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
