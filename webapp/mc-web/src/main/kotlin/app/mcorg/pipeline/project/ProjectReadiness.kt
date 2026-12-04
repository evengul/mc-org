package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask

/**
 * "Ready to mark done" has one definition (MCO-737, docs-ia "Project state"): everything declared
 * is gathered AND every task is ticked. Gathered alone is not ready, and tasks alone are not ready
 * while any gathering is left. The page's Next up, the header's Mark done and the roadmap's notes
 * all read it here.
 *
 * Seam never sets Done itself. It cannot see the build, so ready is an offer the player accepts.
 */
object ProjectReadiness {

    /** What readiness is decided on, and what "Not yet" is remembered against. */
    data class Facts(
        /** Declared gathering that counts: ignored rows left out. */
        val required: Long,
        /** Collected towards [required], never counted past it. */
        val collected: Long,
        val tasksTotal: Int,
        val tasksDone: Int,
        /** The newest task, so a task replaced by another is still a change. */
        val newestTaskId: Int,
    ) {
        /** Nothing declared means nothing is outstanding. */
        val gathered: Boolean get() = collected >= required
        val tasksFinished: Boolean get() = tasksDone >= tasksTotal

        /** A project with no gathering and no tasks has nothing to be finished. */
        val hasWork: Boolean get() = required > 0 || tasksTotal > 0

        val signature: String get() = "$tasksTotal:$tasksDone:$newestTaskId:$required:$collected"
    }

    fun factsOf(resources: List<ResourceGatheringItem>, tasks: List<ActionTask>): Facts {
        val counted = resources.filter { !it.ignored }
        return Facts(
            required = counted.sumOf { it.required.toLong() },
            collected = counted.sumOf { minOf(it.collected, it.required).toLong() },
            tasksTotal = tasks.size,
            tasksDone = tasks.count { it.completed },
            newestTaskId = tasks.maxOfOrNull { it.id } ?: 0,
        )
    }

    /** Only an open project can be offered Done: the other states have their own way forward. */
    fun isReady(state: ProjectState, facts: Facts): Boolean =
        state == ProjectState.OPEN && facts.hasWork && facts.gathered && facts.tasksFinished

    /** Ready, and the player has not said "Not yet" to exactly this. */
    fun isOffered(project: Project, facts: Facts): Boolean =
        isReady(project.state, facts) && project.readyDismissedSignature != facts.signature
}
