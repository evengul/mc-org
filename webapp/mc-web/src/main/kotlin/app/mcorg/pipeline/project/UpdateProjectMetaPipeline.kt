package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.event.ProjectStatusChanged
import app.mcorg.event.actorDisplayName
import app.mcorg.event.eventBus
import java.time.Instant
import app.mcorg.pipeline.PipelineScope
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.ValidationSteps
import app.mcorg.pipeline.resources.invalidateDemandOnStateChange
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond

// ---------------------------------------------------------------------------
// GET field fragments (view / edit toggle)
// ---------------------------------------------------------------------------

/**
 * PATCH /worlds/{worldId}/projects/{projectId}/meta — name and location from the header's one Edit
 * form (MCO-735). Any member of the world may do it (docs-business, "Admin is for the real hard
 * stuff"); the route admits members and nobody else, so there is no role to check here (MCO-626).
 *
 * Both fields are validated before either is written, so a bad coordinate cannot leave the new
 * name saved beside an error. A blank location leaves the location as it is; one coordinate
 * without the other is a validation error on the one that is missing. Answers with a page refresh,
 * because the name is in the header, the breadcrumb and the title.
 */
suspend fun ApplicationCall.handleUpdateProjectDetails() {
    val parameters = receiveParameters()
    val projectId = getProjectId()

    handlePipeline<Unit>(
        onSuccess = { refreshClientPage() }
    ) {
        val name = ValidateProjectNameInputStep.run(parameters)
        val coords = ValidateOptionalProjectLocationInputStep.run(parameters)
        UpdateProjectNameStep(projectId).run(name)
        if (coords != null) UpdateProjectLocationStep(projectId).run(coords)
    }
}

/** Both coordinates blank: no location change. Otherwise exactly [ValidateProjectLocationInputStep]. */
object ValidateOptionalProjectLocationInputStep : Step<Parameters, AppFailure.ValidationError, Pair<Int, Int>?> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, Pair<Int, Int>?> {
        val noX = input["x"].isNullOrBlank()
        val noZ = input["z"].isNullOrBlank()
        if (noX && noZ) return Result.success(null)
        // Half a location is not one: say which coordinate is missing rather than guess it.
        val missing = listOfNotNull("x".takeIf { noX }, "z".takeIf { noZ })
        if (missing.isNotEmpty()) {
            return Result.failure(
                AppFailure.ValidationError(missing.map { ValidationFailure.CustomValidation(it, "Give both coordinates, or neither") })
            )
        }
        return ValidateProjectLocationInputStep.process(input).map { it }
    }
}

private suspend fun ApplicationCall.refreshClientPage() {
    response.headers.append("HX-Refresh", "true")
    respond(HttpStatusCode.OK, "")
}

object ValidateProjectNameInputStep : Step<Parameters, AppFailure.ValidationError, String> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, String> =
        ValidationSteps.required("name") { AppFailure.ValidationError(listOf(it)) }
            .process(input)
            .flatMap { name ->
                ValidationSteps.validateLength("name", 3, 100) { AppFailure.ValidationError(listOf(it)) }.process(name)
            }
}

data class UpdateProjectNameStep(val projectId: Int) : Step<String, AppFailure.DatabaseError, String> {
    override suspend fun process(input: String): Result<AppFailure.DatabaseError, String> =
        DatabaseSteps.update<String>(
            sql = SafeSQL.update("UPDATE projects SET name = ?, updated_at = NOW() WHERE id = ?"),
            parameterSetter = { statement, name ->
                statement.setString(1, name)
                statement.setInt(2, projectId)
            }
        ).process(input).map { input }
}

// ---------------------------------------------------------------------------
// PATCH state (the header's buttons and Next up's Mark done)
// ---------------------------------------------------------------------------

suspend fun ApplicationCall.handleUpdateProjectStateInline() {
    val parameters = receiveParameters()
    val projectId = getProjectId()

    // The header's buttons and Next up's Mark done change what the whole page says (badge,
    // buttons, Next up, the roadmap's notes), so the answer is a refresh rather than a fragment (MCO-735).
    handlePipeline<Project>(
        onSuccess = { refreshClientPage() }
    ) {
        val target = ValidateProjectStateInputStep.run(parameters)
        val reason = ValidateStateReasonInputStep.run(parameters)
        changeProjectState(this@handleUpdateProjectStateInline, projectId, target, reason)
    }
}

/**
 * The one way a project's state changes: validate the transition, write it, invalidate what
 * counted on the old state, publish the event. The inline editor and the settings page's Shelve
 * and Decommission buttons all come through here, so none of them can skip a step.
 */
internal suspend fun PipelineScope<AppFailure>.changeProjectState(
    call: ApplicationCall,
    projectId: Int,
    target: ProjectState,
    reason: String?,
): Project {
    val user = call.getUser()
    val worldId = call.getWorldId()
    val bus = call.eventBus

    val current = GetProjectStateStep.run(projectId)
    ValidateStateTransitionStep(current).run(target)
    val newState = UpdateProjectStateStep(projectId, reason).run(target)
    // Crossing DONE is what adds or removes this project's output as world supply, so every
    // other project's stored plan may now be wrong (MCO-404). Decommissioning leaves DONE
    // too, so a stopped farm invalidates the plans that counted on it (MCO-541).
    invalidateDemandOnStateChange(worldId, projectId, current, newState)
    val project = GetProjectByIdStep.run(projectId)
    // The only door a state change has, so without this no state change a player makes
    // reaches a webhook subscriber (MCO-620).
    bus.publish(
        ProjectStatusChanged(
            worldId, user.id, Instant.now(), projectId, current, newState,
            actorName = user.actorDisplayName(), projectName = project.name,
        )
    )
    return project
}

object ValidateProjectLocationInputStep : Step<Parameters, AppFailure.ValidationError, Pair<Int, Int>> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, Pair<Int, Int>> {
        val x = ValidationSteps.requiredInt("x") { AppFailure.ValidationError(listOf(it)) }.process(input)
        val z = ValidationSteps.requiredInt("z") { AppFailure.ValidationError(listOf(it)) }.process(input)

        val errors = mutableListOf<ValidationFailure>()
        if (x is Result.Failure) errors.addAll(x.error.errors)
        if (z is Result.Failure) errors.addAll(z.error.errors)
        if (errors.isNotEmpty()) {
            return Result.failure(AppFailure.ValidationError(errors.toList()))
        }
        return Result.success(x.getOrNull()!! to z.getOrNull()!!)
    }
}

data class UpdateProjectLocationStep(val projectId: Int) : Step<Pair<Int, Int>, AppFailure.DatabaseError, Pair<Int, Int>> {
    override suspend fun process(input: Pair<Int, Int>): Result<AppFailure.DatabaseError, Pair<Int, Int>> =
        DatabaseSteps.update<Pair<Int, Int>>(
            sql = SafeSQL.update(
                """
                UPDATE projects
                SET location_x = ?,
                    location_z = ?,
                    location_y = COALESCE(location_y, 0),
                    location_dimension = COALESCE(location_dimension, 'OVERWORLD'),
                    updated_at = NOW()
                WHERE id = ?
                """.trimIndent()
            ),
            parameterSetter = { statement, (x, z) ->
                statement.setInt(1, x)
                statement.setInt(2, z)
                statement.setInt(3, projectId)
            }
        ).process(input).map { input }
}
