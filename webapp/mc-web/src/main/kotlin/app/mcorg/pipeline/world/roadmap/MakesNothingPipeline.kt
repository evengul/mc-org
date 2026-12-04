package app.mcorg.pipeline.world.roadmap

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.utils.getWorldId
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/**
 * Every project of [worldId] whose player said "it makes nothing" (MCO-727): the DONE panel's rows
 * that read "makes nothing" and no longer offer the two actions.
 */
data class GetMakesNothingStep(val worldId: Int) : Step<Unit, AppFailure.DatabaseError, Set<Int>> {

    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, Set<Int>> =
        DatabaseSteps.query<Unit, Set<Int>>(
            sql = SafeSQL.select("SELECT id FROM projects WHERE world_id = ? AND makes_nothing"),
            parameterSetter = { statement, _ -> statement.setInt(1, worldId) },
            resultMapper = { rs ->
                buildSet {
                    while (rs.next()) add(rs.getInt("id"))
                }
            },
        ).process(Unit)
}

/**
 * `It makes nothing` on the roadmap's DONE panel (MCO-727): the player's answer for a finished
 * project that declares no production.
 *
 * One statement checks what the button promises: a Done project of this world that declares no
 * production. Asking twice is not an error, so a project already marked is the one row it matches
 * again. "0 rows" therefore means the project is not Done, or it declares something, or it is not
 * in this world, and is refused. Admin-only (plugin on the route), beside `gather-instead`: the
 * answer decides which panel the roadmap everyone opens lists the project under.
 */
suspend fun ApplicationCall.handleMakesNothing() {
    val worldId = getWorldId()
    val projectId = receiveParameters()["project"]?.toIntOrNull()
        ?: return defaultHandleError(AppFailure.customValidationError("project", "Pick a project"))

    val stored = DatabaseSteps.update<Unit>(
        sql = SafeSQL.update("""
            UPDATE projects
            SET makes_nothing = TRUE
            WHERE id = ?
              AND world_id = ?
              AND state = ?
              AND NOT EXISTS (SELECT 1 FROM project_supplied_items s WHERE s.project_id = projects.id)
        """.trimIndent()),
        parameterSetter = { statement, _ ->
            statement.setInt(1, projectId)
            statement.setInt(2, worldId)
            statement.setString(3, ProjectState.DONE.name)
        }
    ).process(Unit)

    when (stored) {
        is Result.Failure -> return defaultHandleError(stored.error)
        is Result.Success -> if (stored.value == 0) {
            return defaultHandleError(
                AppFailure.customValidationError("project", "Only a finished project that makes nothing declared can be marked as making nothing")
            )
        }
    }

    backToRoadmap(worldId)
}
