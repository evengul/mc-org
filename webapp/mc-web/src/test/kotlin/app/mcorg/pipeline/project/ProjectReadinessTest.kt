package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import app.mcorg.presentation.templated.dsl.pages.overallProgressTotals
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The one definition of "ready to mark done" (MCO-737): all gathered AND all tasks done. */
class ProjectReadinessTest {

    private fun row(required: Int, collected: Int, ignored: Boolean = false) = ResourceGatheringItem(
        id = 1, projectId = 1, itemId = "minecraft:sand", name = "Sand",
        required = required, collected = collected, ignored = ignored,
    )

    private fun task(id: Int, completed: Boolean) = ActionTask(id = id, projectId = 1, name = "t$id", completed = completed)

    private fun facts(
        resources: List<ResourceGatheringItem>,
        tasks: List<ActionTask>,
        plan: GatheringPlan? = null,
        progress: Map<String, Int> = emptyMap(),
    ) =
        ProjectReadiness.factsOf(resources, tasks, plan, progress)

    @Test
    fun `all gathered and every task done is ready`() {
        val f = facts(listOf(row(10, 10)), listOf(task(1, true), task(2, true)))
        assertTrue(ProjectReadiness.isReady(ProjectState.OPEN, f))
    }

    @Test
    fun `gathered but a task open is not ready`() {
        val f = facts(listOf(row(10, 10)), listOf(task(1, true), task(2, false)))
        assertFalse(ProjectReadiness.isReady(ProjectState.OPEN, f))
    }

    @Test
    fun `every task done but gathering left is not ready`() {
        val f = facts(listOf(row(10, 9)), listOf(task(1, true)))
        assertFalse(ProjectReadiness.isReady(ProjectState.OPEN, f))
    }

    @Test
    fun `a project with only tasks is ready when they are ticked, and one with only gathering when it is gathered`() {
        assertTrue(ProjectReadiness.isReady(ProjectState.OPEN, facts(emptyList(), listOf(task(1, true)))))
        assertTrue(ProjectReadiness.isReady(ProjectState.OPEN, facts(listOf(row(5, 5)), emptyList())))
    }

    @Test
    fun `a project with nothing to do is not ready`() {
        assertFalse(ProjectReadiness.isReady(ProjectState.OPEN, facts(emptyList(), emptyList())))
    }

    @Test
    fun `ignored rows and surplus collected do not change what is gathered`() {
        val f = facts(listOf(row(10, 99), row(50, 0, ignored = true)), listOf(task(1, true)))
        assertEquals(10, f.required)
        assertEquals(10, f.collected)
        assertTrue(ProjectReadiness.isReady(ProjectState.OPEN, f))
    }

    @Test
    fun `only an open project is offered Done`() {
        val f = facts(listOf(row(10, 10)), listOf(task(1, true)))
        listOf(ProjectState.PAUSED, ProjectState.DONE, ProjectState.SHELVED, ProjectState.DECOMMISSIONED).forEach {
            assertFalse(ProjectReadiness.isReady(it, f), it.name)
        }
    }

    @Test
    fun `a new task, a ticked task or a changed quantity changes the signature`() {
        val base = facts(listOf(row(10, 10)), listOf(task(1, true)))
        val signatures = setOf(
            base.signature,
            facts(listOf(row(10, 10)), listOf(task(1, true), task(2, true))).signature,
            facts(listOf(row(10, 10)), listOf(task(1, false))).signature,
            facts(listOf(row(12, 10)), listOf(task(1, true))).signature,
            facts(listOf(row(10, 10)), listOf(task(3, true))).signature,
        )
        assertEquals(5, signatures.size)
    }

    /** A plan whose declared target (planks) is done but whose intermediate (logs) is not. */
    private fun planOf(): GatheringPlan {
        fun item(n: String) = Item("minecraft:$n", n)
        val mine = SourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/oak_log.json")
        val craft = SourceNode(ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPED, "recipe.json")
        return GatheringPlan(
            nodes = mapOf(
                "minecraft:planks" to PlanNode(
                    item = item("planks"), quantity = 40, crafts = 10, leftover = 0,
                    status = PlanNodeStatus.RESOLVED, source = craft, producedQuantity = 4,
                ),
                "minecraft:log" to PlanNode(
                    item = item("log"), quantity = 10, crafts = 10, leftover = 0,
                    status = PlanNodeStatus.RAW_GATHER, source = mine,
                ),
            ),
            targets = listOf(PlanTarget(item("planks"), 40)),
        )
    }

    @Test
    fun `declared rows done but the plan's intermediates not is not ready, and the meter agrees`() {
        val resources = listOf(ResourceGatheringItem(1, 1, "minecraft:planks", "Planks", required = 40, collected = 40))
        val plan = planOf()
        val progress = mapOf("minecraft:planks" to 40)

        val f = facts(resources, listOf(task(1, true)), plan, progress)

        assertFalse(ProjectReadiness.isReady(ProjectState.OPEN, f))
        val (required, collected) = overallProgressTotals(resources, plan, progress)
        assertEquals(50L, required)
        assertEquals(40L, collected, "the meter reads 80%, not 100%")
        assertEquals(required, f.required)
        assertEquals(collected, f.collected)
    }

    @Test
    fun `the plan fully gathered is ready, and ready and meter reach 100 percent together`() {
        val resources = listOf(ResourceGatheringItem(1, 1, "minecraft:planks", "Planks", required = 40, collected = 40))
        val progress = mapOf("minecraft:planks" to 40, "minecraft:log" to 10)

        val f = facts(resources, listOf(task(1, true)), planOf(), progress)

        assertTrue(ProjectReadiness.isReady(ProjectState.OPEN, f))
        assertEquals(overallProgressTotals(resources, planOf(), progress), f.required to f.collected)
    }
}
