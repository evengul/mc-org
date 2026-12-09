package app.mcorg.pipeline.resources

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.SupplySource
import app.mcorg.engine.plan.TagAssumption
import app.mcorg.engine.plan.TargetTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * MCO-249: what a report writes down for a node the graph has no source for, and who chose it.
 * The graph-backed parts (alternatives, the cost breakdown) are pinned in `SourceReportIT`.
 */
class SourceReportSnapshotTest {

    private val nugget = Item("minecraft:iron_nugget", "Iron Nugget (Item)")

    private fun snapshot(node: TargetTree, overrides: PlanOverrides = PlanOverrides.NONE, assumptions: List<TagAssumption> = emptyList()) =
        snapshotSourceReport("1.21.11", nugget.id, node, overrides, assumptions, graph = null, model = null)

    @Test
    fun `a supplied line names what supplies it as the chosen source`() {
        val node = TargetTree(nugget, 10, 10, PlanNodeStatus.SUPPLIED, supply = SupplySource.Farm("Bartering setup"))

        val s = snapshot(node)

        assertEquals("supplied by Bartering setup", s.chosenSource)
        assertEquals("SUPPLIED", s.nodeStatus)
        assertEquals("No graph for this version.", s.alternatives)
        assertNull(s.costBreakdown)
    }

    @Test
    fun `a blocked line has no chosen source`() {
        assertNull(snapshot(TargetTree(nugget, 10, 10, PlanNodeStatus.BLOCKED)).chosenSource)
    }

    @Test
    fun `only a pinned source is the player's choice, not a tag answered with the item`() {
        val node = TargetTree(nugget, 10, 10, PlanNodeStatus.RAW_GATHER)

        assertEquals(SourceChosenBy.PLANNER, snapshot(node).chosenBy)
        // Answering a tag with this item chose which item; how to get it is still the planner's.
        assertEquals(SourceChosenBy.PLANNER, snapshot(node, PlanOverrides(tagMember = mapOf("#minecraft:nuggets" to nugget.id))).chosenBy)
        assertEquals(SourceChosenBy.PLAYER, snapshot(node, PlanOverrides(sourceByItem = mapOf(nugget.id to "k:x"))).chosenBy)
    }

    @Test
    fun `the project's choices are listed, the planner's own answers marked`() {
        val s = snapshot(
            TargetTree(nugget, 10, 10, PlanNodeStatus.RAW_GATHER),
            PlanOverrides(sourceByItem = mapOf("minecraft:b" to "k:b"), tagMember = mapOf("#minecraft:a" to "minecraft:a1")),
            listOf(TagAssumption("#minecraft:coals", "Coals", "minecraft:coal", "Coal", 0.012)),
        )

        assertEquals(
            "pinned  minecraft:b -> k:b\nanswered  #minecraft:a -> minecraft:a1\nanswered for you  #minecraft:coals -> minecraft:coal  (1.2% of the plan)",
            s.overrides,
        )
    }
}
