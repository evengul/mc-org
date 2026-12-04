package app.mcorg.pipeline.task

import app.mcorg.domain.model.task.ActionTask

/** One stop in a project's plan: a task, or the one Gathering block that holds the work list (MCO-736). */
sealed interface PlanItem {
    data class Task(val task: ActionTask) : PlanItem
    data object Gathering : PlanItem
}

enum class MoveDirection {
    UP, DOWN;

    companion object {
        fun of(value: String?): MoveDirection? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * Tasks and the Gathering block as one ordered list. What is stored is `action_task.position` for
 * each task and `projects.gathering_position`, the number of tasks that come before the block, so
 * a project nobody has arranged reads gathering first and the tasks in the order they were written.
 *
 * Pure: the moves are decided here and the write only stores their result.
 */
object PlanOrder {

    /** [tasks] in written order (`position`, then id). A position past the end is the end. */
    fun of(tasks: List<ActionTask>, gatheringPosition: Int, hasGathering: Boolean = true): List<PlanItem> {
        val items = tasks.map<ActionTask, PlanItem> { PlanItem.Task(it) }.toMutableList()
        if (hasGathering) items.add(gatheringPosition.coerceIn(0, tasks.size), PlanItem.Gathering)
        return items
    }

    /** One step of [item] towards [direction], or null when it is already at that end of the plan. */
    fun move(items: List<PlanItem>, item: PlanItem, direction: MoveDirection): List<PlanItem>? {
        val from = items.indexOf(item)
        if (from < 0) return null
        val to = if (direction == MoveDirection.UP) from - 1 else from + 1
        if (to !in items.indices) return null
        return items.toMutableList().also { java.util.Collections.swap(it, from, to) }
    }

    /**
     * What to store for [items]: the task ids in order, and how many of them come before the block
     * (null when the plan has no block, which leaves the stored value alone).
     */
    fun stored(items: List<PlanItem>): Pair<List<Int>, Int?> {
        val taskIds = items.filterIsInstance<PlanItem.Task>().map { it.task.id }
        val before = items.indexOf(PlanItem.Gathering).takeIf { it >= 0 }
        return taskIds to before
    }
}
