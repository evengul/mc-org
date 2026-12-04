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
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.projectLocationEditFragment
import app.mcorg.presentation.templated.dsl.projectLocationViewFragment
import app.mcorg.presentation.templated.dsl.projectNameEditFragment
import app.mcorg.presentation.templated.dsl.projectNameViewFragment
import app.mcorg.presentation.templated.dsl.projectStateEditFragment
import app.mcorg.presentation.templated.dsl.projectStateViewFragment
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond

// ---------------------------------------------------------------------------
// GET field fragments (view / edit toggle)
// ---------------------------------------------------------------------------

/**
 * A meta field, viewed or being edited. Any member of the world may edit a project's name, state
 * and location (docs-business, "Admin is for the real hard stuff"); the route admits members and
 * nobody else, so there is no role to check here (MCO-626).
 */
private suspend fun ApplicationCall.renderMetaField(
    render: (project: Project, edit: Boolean) -> String
) {
    val projectId = getProjectId()

    when (val result = GetProjectByIdStep.process(projectId)) {
        is Result.Success -> respondHtml(render(result.value, request.queryParameters["mode"] == "edit"))
        is Result.Failure -> defaultHandleError(result.error)
    }
}

suspend fun ApplicationCall.handleGetProjectNameField() = renderMetaField { project, edit ->
    if (edit) projectNameEditFragment(project) else projectNameViewFragment(project)
}

suspend fun ApplicationCall.handleGetProjectStateField() = renderMetaField { project, edit ->
    if (edit) projectStateEditFragment(project) else projectStateViewFragment(project)
}

suspend fun ApplicationCall.handleGetProjectLocationField() = renderMetaField { project, edit ->
    if (edit) projectLocationEditFragment(project) else projectLocationViewFragment(project)
}

// ---------------------------------------------------------------------------
// PATCH name
// ---------------------------------------------------------------------------

suspend fun ApplicationCall.handleUpdateProjectName() {
    val parameters = receiveParameters()
    val projectId = getProjectId()

    handlePipeline<Project>(
        onSuccess = { respondHtml(projectNameViewFragment(it)) }
    ) {
        val name = ValidateProjectNameInputStep.run(parameters)
        UpdateProjectNameStep(projectId).run(name)
        GetProjectByIdStep.run(projectId)
    }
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
// PATCH state (inline editor — reuses the state steps, returns the meta field)
// ---------------------------------------------------------------------------

suspend fun ApplicationCall.handleUpdateProjectStateInline() {
    val parameters = receiveParameters()
    val projectId = getProjectId()

    // A button that changes what the whole page says (Mark done on Next up) asks for a refresh
    // instead of the meta field's fragment, so the header and the plan cannot disagree (MCO-737).
    val refresh = parameters["refresh"] == "true"
    handlePipeline<Project>(
        onSuccess = {
            if (refresh) {
                response.headers.append("HX-Refresh", "true")
                respond(HttpStatusCode.OK, "")
            } else {
                respondHtml(projectStateViewFragment(it))
            }
        }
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

// ---------------------------------------------------------------------------
// PATCH location (X/Z; Y and dimension default to 0 / OVERWORLD when first set)
// ---------------------------------------------------------------------------

suspend fun ApplicationCall.handleUpdateProjectLocation() {
    val parameters = receiveParameters()
    val projectId = getProjectId()

    handlePipeline<Project>(
        onSuccess = { respondHtml(projectLocationViewFragment(it)) }
    ) {
        val coords = ValidateProjectLocationInputStep.run(parameters)
        UpdateProjectLocationStep(projectId).run(coords)
        GetProjectByIdStep.run(projectId)
    }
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
