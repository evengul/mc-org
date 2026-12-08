package app.mcorg.pipeline.task

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.pipeline.project.respondGatheringPlannerContent
import app.mcorg.pipeline.task.commonsteps.GetActionTasksForProjectStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.respondBadRequest
import app.mcorg.presentation.handler.respondRefusal
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getTaskId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.templated.dsl.pages.planHasGathering
import app.mcorg.pipeline.resources.derivePlanForPage
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.pipeline.project.GetProjectPageWorldStep
import app.mcorg.pipeline.project.ProjectPageWorld
import app.mcorg.pipeline.resources.GetDemandStateStep
import app.mcorg.pipeline.resources.PreloadedPlanInputs
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import io.ktor.server.application.ApplicationCall

/**
 * Moves one task, or the Gathering block, one step up or down the project's plan (MCO-736). Each
 * press is one request and saves at once. The answer is the whole plan, still in arrange mode,
 * because a move changes what the next press can do.
 *
 * `PATCH .../tasks/{taskId}/move` and `PATCH .../plan/order/gathering`, both with `direction=up|down`.
 */
suspend fun ApplicationCall.handleMoveTask() = movePlanItem { tasks -> tasks.firstOrNull { it.id == getTaskId() }?.let { PlanItem.Task(it) } }

suspend fun ApplicationCall.handleMoveGathering() = movePlanItem { PlanItem.Gathering }

private suspend fun ApplicationCall.movePlanItem(
    which: (tasks: List<app.mcorg.domain.model.task.ActionTask>) -> PlanItem?,
) {
    val projectId = getProjectId()
    val direction = MoveDirection.of(receiveDirection())
        ?: return respondBadRequest()

    val worldId = getWorldId()

    // The order is not an input to derivation, so the plan derived here is also the plan after the
    // move, and the render takes it rather than deriving again (MCO-815). Its inputs are read the
    // way the planner region reads them (MCO-822): the demand state first and alone (MCO-584), then
    // everything keyed by the ids together, the `world` row once for the derivation and the render.
    val demandState = GetDemandStateStep(projectId).process(Unit).getOrNull()
    val (projectRead, tasksRead, resourcesRead, world) = coroutineScope {
        val project = async { GetProjectByIdStep.process(projectId) }
        val tasks = async { GetActionTasksForProjectStep.process(projectId) }
        val resources = async { GetAllResourceGatheringItemsStep.process(projectId) }
        val world = async { GetProjectPageWorldStep.process(worldId).getOrNull() }
        MoveReads(project.await(), tasks.await(), resources.await(), world.await())
    }
    val project = when (projectRead) {
        is Result.Success -> projectRead.value
        is Result.Failure -> return defaultHandleError(projectRead.error)
    }
    val tasks = when (tasksRead) {
        is Result.Success -> tasksRead.value
        is Result.Failure -> return defaultHandleError(tasksRead.error)
    }

    // The same rule the page uses to decide whether a Gathering block is drawn, so a press never
    // swaps with a block the player cannot see.
    val resources = resourcesRead.getOrNull().orEmpty()
    val preloaded = world?.version?.let { version ->
        resourcesRead.getOrNull()?.let { items -> PreloadedPlanInputs(demandState, version, world.woodSpecies, items) }
    }
    val plan = when (val r = derivePlanForPage(projectId, worldId, preloaded)) {
        is Result.Success -> r.value
        is Result.Failure -> return defaultHandleError(r.error)
    }
    val item = which(tasks) ?: return respondRefusal(
        HttpStatusCode.Conflict,
        "Can't move it",
        "That task is gone. Reload the page to see the plan as it is.",
        "plan-move-refused",
    )

    val items = PlanOrder.of(tasks, project.gatheringPosition, planHasGathering(plan, resources, tasks))
    val moved = PlanOrder.move(items, item, direction)
    if (moved == null) {
        return respondRefusal(
            HttpStatusCode.Conflict,
            "Can't move it there",
            if (direction == MoveDirection.UP) "It is already first in the plan." else "It is already last in the plan.",
            "plan-move-refused",
        )
    }

    when (val saved = SavePlanOrderStep(projectId).process(moved)) {
        is Result.Success -> respondGatheringPlannerContent(arrange = true, derived = Result.success(plan), knownWorld = world)
        is Result.Failure -> defaultHandleError(saved.error)
    }
}

private data class MoveReads(
    val project: Result<AppFailure, Project>,
    val tasks: Result<AppFailure, List<ActionTask>>,
    val resources: Result<AppFailure, List<ResourceGatheringItem>>,
    val world: ProjectPageWorld?,
)

private fun ApplicationCall.receiveDirection(): String? = request.queryParameters["direction"]

/** Stores a plan's order: every task's position, and where the Gathering block sits among them. */
data class SavePlanOrderStep(val projectId: Int) : Step<List<PlanItem>, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: List<PlanItem>): Result<AppFailure.DatabaseError, Unit> {
        val (taskIds, gatheringBefore) = PlanOrder.stored(input)
        return DatabaseSteps.transaction<List<PlanItem>, Unit> { connection ->
            object : Step<List<PlanItem>, AppFailure.DatabaseError, Unit> {
                override suspend fun process(input: List<PlanItem>): Result<AppFailure.DatabaseError, Unit> {
                    val positions = DatabaseSteps.update<Unit>(
                        sql = SafeSQL.update(
                            """
                            UPDATE action_task t
                            SET position = u.ord - 1
                            FROM unnest(?) WITH ORDINALITY AS u(id, ord)
                            WHERE t.id = u.id AND t.project_id = ?
                            """.trimIndent()
                        ),
                        parameterSetter = { statement, _ ->
                            statement.setArray(1, statement.connection.createArrayOf("integer", taskIds.toTypedArray()))
                            statement.setInt(2, projectId)
                        },
                        transactionConnection = connection,
                    ).process(Unit)
                    if (positions is Result.Failure) return positions
                    if (gatheringBefore == null) return Result.success(Unit)
                    return DatabaseSteps.update<Unit>(
                        sql = SafeSQL.update("UPDATE projects SET gathering_position = ? WHERE id = ?"),
                        parameterSetter = { statement, _ ->
                            statement.setInt(1, gatheringBefore)
                            statement.setInt(2, projectId)
                        },
                        transactionConnection = connection,
                    ).process(Unit).map { }
                }
            }
        }.process(input)
    }
}
