package app.mcorg.pipeline.resources

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * MCO-629: Copper Library needs 6,055 Spruce Log, 768 of it a declared target and 5,287 derived.
 * The plan asks for the target net of what is logged; the line subtracts what is logged itself.
 */
class LoggedAgainstTargetsTest {

    private val spruce = Item("minecraft:spruce_log", "Spruce Log")
    private val barrel = Item("minecraft:barrel", "Barrel")

    private fun row(itemId: String, required: Int, collected: Int, ignored: Boolean = false) =
        ResourceGatheringItem(
            id = 0, projectId = 1, itemId = itemId, name = itemId,
            required = required, collected = collected, ignored = ignored,
        )

    /** The planner's plan: [spruceQuantity] of Spruce Log, whatever share of it is target. */
    private fun plan(spruceQuantity: Long) = GatheringPlan(
        nodes = mapOf(
            spruce.id to PlanNode(spruce, spruceQuantity, spruceQuantity, 0, PlanNodeStatus.RAW_GATHER),
            barrel.id to PlanNode(barrel, 100, 100, 0, PlanNodeStatus.RAW_GATHER),
        ),
        targets = listOf(PlanTarget(barrel, 100)),
    )

    private fun lineOf(plan: GatheringPlan, items: List<ResourceGatheringItem>): Long =
        LoggedAgainstTargets.addedBack(plan, LoggedAgainstTargets.of(items)).nodes.getValue(spruce.id).quantity

    @Test
    fun `a line that is part target and part derived reads the whole need`() {
        // 768 target − 500 logged + 5,287 derived.
        val line = lineOf(plan(5_555), listOf(row(spruce.id, 768, 500), row(barrel.id, 100, 0)))

        assertEquals(6_055, line)
        assertEquals(5_555, line - 500, "what is left, with the 500 subtracted once")
    }

    @Test
    fun `logging past the target takes the excess off the derived demand`() {
        // The target is logged in full, so the plan asks only for the 5,287 derived.
        val line = lineOf(plan(5_287), listOf(row(spruce.id, 768, 1_000)))

        assertEquals(6_055, line)
        assertEquals(5_055, line - 1_000)
    }

    @Test
    fun `an ignored row is not a target, so nothing is added back`() {
        assertEquals(5_287, lineOf(plan(5_287), listOf(row(spruce.id, 768, 500, ignored = true))))
    }

    @Test
    fun `a line with nothing logged against a target is the plan's own`() {
        val plan = plan(6_055)

        assertSame(plan, LoggedAgainstTargets.addedBack(plan, LoggedAgainstTargets.of(listOf(row(spruce.id, 768, 0)))))
    }

    @Test
    fun `the targets keep their net amounts`() {
        val added = LoggedAgainstTargets.addedBack(plan(5_555), mapOf(barrel.id to 40L))

        assertEquals(140, added.nodes.getValue(barrel.id).quantity)
        assertEquals(100, added.targets.single().amount, "the drill and the feeds labels read what is left of a target")
    }
}
