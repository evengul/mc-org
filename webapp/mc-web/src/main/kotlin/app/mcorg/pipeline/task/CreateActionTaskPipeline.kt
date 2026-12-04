package app.mcorg.pipeline.task

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.ValidationSteps
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.task.commonsteps.CountActionTasksInProjectWithTaskIdStep
import app.mcorg.pipeline.task.commonsteps.CountCompletedActionTasksStep
import app.mcorg.pipeline.task.commonsteps.GetActionTaskStep
import app.mcorg.pipeline.project.respondGatheringPlannerContent
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.templated.dsl.taskRowFragment
import app.mcorg.presentation.templated.dsl.pages.headerTasksOobFragment
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import kotlinx.html.div
import kotlinx.html.stream.createHTML

private data class UpdatedActionTaskProgress(
    val task: ActionTask,
    val totalTasksInProject: Int,
    val completedTasksInProject: Int
)

suspend fun ApplicationCall.handleCreateActionTask() {
    val parameters = this.receiveParameters()
    val worldId = this.getWorldId()
    val projectId = this.getProjectId()

    handlePipeline(
        // The whole plan, not a row: a new task goes to the bottom of the plan, and which end of
        // the Gathering block that is depends on where the player has put it (MCO-736).
        // The header's tasks meter changes with it, so it rides along out of band (MCO-735).
        onSuccess = {
            // A new open task withdraws the Ready offer, Next up and the header's Mark done, and
            // the header sits outside the planner content swapped below (MCO-737; same as
            // ticking, CompleteTaskPipeline). The body stays for a caller that ignores HX-Refresh.
            response.headers.append("HX-Refresh", "true")
            respondGatheringPlannerContent(
                extra = headerTasksOobFragment(it.completedTasksInProject, it.totalTasksInProject),
            )
        },
    ) {
        val name = ValidateCreateActionTaskInputStep.run(parameters)
        val taskId = CreateActionTaskStep(projectId).run(name)
        CacheManager.onTaskCreated(projectId, taskId)
        GetUpdatedActionTaskCountsStep.run(taskId)
    }
}

private object ValidateCreateActionTaskInputStep : Step<Parameters, AppFailure.ValidationError, String> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, String> {
        return ValidationSteps.required("name") { it }.process(input)
            .flatMap { name ->
                ValidationSteps.validateLength("name", minLength = 3, maxLength = 100) { it }.process(name)
            }.mapError { AppFailure.ValidationError(listOf(it)) }
    }
}

private data class CreateActionTaskStep(val projectId: Int) : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String): Result<AppFailure.DatabaseError, Int> {
        return DatabaseSteps.update<String>(
            sql = SafeSQL.insert(
                """
                INSERT INTO action_task (project_id, name, completed, position)
                VALUES (?, ?, FALSE, (SELECT COALESCE(MAX(position) + 1, 0) FROM action_task WHERE project_id = ?))
                RETURNING id
            """.trimIndent()
            ),
            parameterSetter = { statement, name ->
                statement.setInt(1, projectId)
                statement.setString(2, name)
                statement.setInt(3, projectId)
            }
        ).process(input)
    }
}

private object GetUpdatedActionTaskCountsStep : Step<Int, AppFailure.DatabaseError, UpdatedActionTaskProgress> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, UpdatedActionTaskProgress> {
        val task = GetActionTaskStep.process(input)

        if (task is Result.Failure) {
            return task
        }

        val taskCount = CountActionTasksInProjectWithTaskIdStep.process(input).getOrNull() ?: 0
        val completedCount = CountCompletedActionTasksStep.process(input).getOrNull() ?: 0

        return Result.success(UpdatedActionTaskProgress(task.getOrNull()!!, taskCount, completedCount))
    }
}
