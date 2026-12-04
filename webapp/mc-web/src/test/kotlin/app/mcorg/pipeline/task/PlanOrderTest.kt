package app.mcorg.pipeline.task

import app.mcorg.domain.model.task.ActionTask
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlanOrderTest {

    private fun task(id: Int) = ActionTask(id = id, projectId = 1, name = "t$id", completed = false)

    private val tasks = listOf(task(1), task(2), task(3))

    private fun names(items: List<PlanItem>) = items.map {
        when (it) {
            is PlanItem.Task -> "t${it.task.id}"
            PlanItem.Gathering -> "G"
        }
    }

    @Test
    fun `an unarranged project reads gathering first and the tasks in written order`() {
        assertEquals(listOf("G", "t1", "t2", "t3"), names(PlanOrder.of(tasks, gatheringPosition = 0)))
    }

    @Test
    fun `the gathering position is the number of tasks before the block`() {
        assertEquals(listOf("t1", "G", "t2", "t3"), names(PlanOrder.of(tasks, 1)))
        assertEquals(listOf("t1", "t2", "t3", "G"), names(PlanOrder.of(tasks, 3)))
    }

    @Test
    fun `a position past the end or below zero is clamped`() {
        assertEquals(listOf("t1", "t2", "t3", "G"), names(PlanOrder.of(tasks, 99)))
        assertEquals(listOf("G", "t1", "t2", "t3"), names(PlanOrder.of(tasks, -4)))
    }

    @Test
    fun `a project without gathering is only its tasks`() {
        assertEquals(listOf("t1", "t2", "t3"), names(PlanOrder.of(tasks, 2, hasGathering = false)))
    }

    @Test
    fun `a task moves past the gathering block in one step`() {
        val items = PlanOrder.of(tasks, 1) // t1 G t2 t3
        assertEquals(listOf("t1", "t2", "G", "t3"), names(PlanOrder.move(items, PlanItem.Gathering, MoveDirection.DOWN)!!))
        assertEquals(listOf("G", "t1", "t2", "t3"), names(PlanOrder.move(items, PlanItem.Task(tasks[0]), MoveDirection.DOWN)!!))
    }

    @Test
    fun `moving past either end is refused`() {
        val items = PlanOrder.of(tasks, 0) // G t1 t2 t3
        assertNull(PlanOrder.move(items, PlanItem.Gathering, MoveDirection.UP))
        assertNull(PlanOrder.move(items, PlanItem.Task(tasks[2]), MoveDirection.DOWN))
    }

    @Test
    fun `what is stored is the task order and how many tasks come before the block`() {
        val moved = PlanOrder.move(PlanOrder.of(tasks, 0), PlanItem.Gathering, MoveDirection.DOWN)!!
        assertEquals(listOf(1, 2, 3) to 1, PlanOrder.stored(moved))
        assertEquals(listOf(1, 2, 3) to null, PlanOrder.stored(PlanOrder.of(tasks, 0, hasGathering = false)))
    }

    @Test
    fun `direction parses either case and rejects anything else`() {
        assertEquals(MoveDirection.UP, MoveDirection.of("up"))
        assertEquals(MoveDirection.DOWN, MoveDirection.of("DOWN"))
        assertNull(MoveDirection.of("sideways"))
        assertNull(MoveDirection.of(null))
    }
}
