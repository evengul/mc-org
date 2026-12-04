package app.mcorg.pipeline.task

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.task.commonsteps.CountActionTasksInProjectStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.pages.taskProgressOobFragment
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getTaskId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

suspend fun ApplicationCall.handleDeleteActionTask() {
    val projectId = this.getProjectId()
    val taskId = this.getTaskId()

    handlePipeline(
        onSuccess = { (total, completed) ->
            // Same as ticking (CompleteTaskPipeline): Next up, the ready offer and the header's
            // Mark done read the tasks, so the page is drawn again.
            response.headers.append("HX-Refresh", "true")
            respondHtml(taskProgressOobFragment(completed, total))
        },
    ) {
        DeleteTaskKeepingGatheringStep(projectId).run(taskId)
        CacheManager.onTaskDeleted(projectId, taskId)
        GetTaskCountsAfterDeletionStep.run(projectId)
    }
}

/** Both writes or neither: a delete that failed after the block moved up would leave it a place early. */
private data class DeleteTaskKeepingGatheringStep(val projectId: Int) : Step<Int, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Unit> =
        DatabaseSteps.transaction<Int, Unit> { connection ->
            object : Step<Int, AppFailure.DatabaseError, Unit> {
                override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Unit> =
                    KeepGatheringInPlaceStep(projectId, connection).process(input)
                        .flatMap { DeleteTaskStep(connection).process(it) }
            }
        }.process(input)
}

/**
 * The Gathering block is stored as the number of tasks before it, so deleting a task that sits
 * before the block moves the block up one: it keeps its place among what is left (MCO-736).
 */
private data class KeepGatheringInPlaceStep(val projectId: Int, val connection: TransactionConnection) : Step<Int, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Int> =
        DatabaseSteps.update<Int>(
            sql = SafeSQL.update(
                """
                UPDATE projects p
                SET gathering_position = GREATEST(0, p.gathering_position - 1)
                WHERE p.id = ?
                  AND (
                      SELECT COUNT(*) FROM action_task o
                      WHERE o.project_id = p.id
                        AND (o.position, o.id) < (SELECT t.position, t.id FROM action_task t WHERE t.id = ?)
                  ) < p.gathering_position
                """.trimIndent()
            ),
            parameterSetter = { statement, taskId ->
                statement.setInt(1, projectId)
                statement.setInt(2, taskId)
            },
            transactionConnection = connection,
        ).process(input).map { input }
}

private data class DeleteTaskStep(val connection: TransactionConnection) : Step<Int, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Unit> {
        return DatabaseSteps.update<Int>(
            sql = SafeSQL.delete("DELETE FROM action_task WHERE id = ?"),
            parameterSetter = { statement, taskId -> statement.setInt(1, taskId) },
            transactionConnection = connection,
        ).process(input).map { }
    }
}

private object GetTaskCountsAfterDeletionStep : Step<Int, AppFailure.DatabaseError, Pair<Int, Int>> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Pair<Int, Int>> {
        val total = CountActionTasksInProjectStep.process(input).getOrNull() ?: 0
        val completed = DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT COUNT(id) FROM action_task WHERE project_id = ? AND completed = TRUE"),
            parameterSetter = { stmt, projectId -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 }
        ).process(input).getOrNull() ?: 0

        return Result.success(Pair(total, completed))
    }
}
