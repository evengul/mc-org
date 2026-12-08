package app.mcorg.pipeline.task

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.ValidationSteps
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.utils.getProjectId
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond

suspend fun ApplicationCall.handleCreateActionTask() {
    val parameters = this.receiveParameters()
    val projectId = this.getProjectId()

    handlePipeline(
        // A new task goes to the bottom of the plan, and which end of the Gathering block that is
        // depends on where the player has put it (MCO-736). It also withdraws the Ready offer,
        // Next up and the header's Mark done, and the header sits outside the planner content
        // (MCO-737; same as ticking, CompleteTaskPipeline). So the page is redrawn.
        //
        // The body is empty: htmx 4 reloads on HX-Refresh and returns before swapping anything,
        // so a rendered plan here was ~30 statements and ~100 KB nobody read (MCO-817).
        onSuccess = {
            response.headers.append("HX-Refresh", "true")
            respond(HttpStatusCode.OK, "")
        },
    ) {
        val name = ValidateCreateActionTaskInputStep.run(parameters)
        val taskId = CreateActionTaskStep(projectId).run(name)
        CacheManager.onTaskCreated(projectId, taskId)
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
