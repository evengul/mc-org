package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.user.Role
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.pipeline.resources.GetStorageTrackingStep
import app.mcorg.pipeline.resources.SetStorageTrackedInput
import app.mcorg.pipeline.resources.SetStorageTrackedStep
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.label
import app.mcorg.presentation.templated.dsl.pages.ProjectDeletionCounts
import app.mcorg.presentation.templated.dsl.pages.ProjectSettingsData
import app.mcorg.presentation.templated.dsl.pages.projectSettingsPage
import app.mcorg.presentation.templated.dsl.pages.storageTrackingSectionHtml
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.getWorldName
import app.mcorg.presentation.utils.redirectClientOrBrowser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/**
 * GET /worlds/{worldId}/projects/{projectId}/settings
 *
 * Open to every world participant, like the project's own inline fields: what is here changes how
 * the project counts, which any member may already do by hand. The danger zone is drawn for admins
 * only, matching the admin gate on the delete route itself.
 */
suspend fun ApplicationCall.handleGetProjectSettings() {
    val user = getUser()
    val worldId = getWorldId()
    val projectId = getProjectId()

    handlePipeline(
        onSuccess = { data: ProjectSettingsData -> respondHtml(projectSettingsPage(user, data)) }
    ) {
        val project = GetProjectByIdStep.run(projectId)
        val tracking = GetStorageTrackingStep.run(projectId)
        val isAdmin = ValidateWorldMemberRole<Unit>(user, Role.ADMIN, worldId).process(Unit) is Result.Success
        ProjectSettingsData(
            project = project,
            worldName = getWorldName(worldId),
            isWorldAdmin = isAdmin,
            tracking = tracking,
            deletion = CountProjectDeletionStep.run(projectId),
        )
    }
}

/** What goes with a project, for the danger zone's one sentence (MCO-730). */
private val CountProjectDeletionStep = DatabaseSteps.query<Int, ProjectDeletionCounts>(
    SafeSQL.select(
        """
        SELECT
            (SELECT COUNT(*) FROM resource_gathering WHERE project_id = ?),
            (SELECT COUNT(*) FROM action_task WHERE project_id = ?),
            (SELECT COUNT(*) FROM project_productions WHERE project_id = ?)
        """.trimIndent()
    ),
    parameterSetter = { statement, projectId ->
        statement.setInt(1, projectId)
        statement.setInt(2, projectId)
        statement.setInt(3, projectId)
    },
    resultMapper = { rs ->
        if (rs.next()) ProjectDeletionCounts(rs.getInt(1), rs.getInt(2), rs.getInt(3)) else ProjectDeletionCounts()
    },
)

/**
 * POST /worlds/{worldId}/projects/{projectId}/settings/shelve (MCO-732)
 *
 * Sets the project aside. The state vocabulary has two shelved states and no new one is added:
 * CANCELLED for a project that was never finished, ARCHIVED for a Done farm that is put away.
 * Either way it lands under Shelved on the roadmap, and "Take off the shelf" goes back to PENDING.
 * Anything already shelved, and a decommissioned farm (it is under Stopped, not in the plan, and
 * archiving it would only hide it), is refused: a stale tab or a double POST must not move a
 * shelved project between the two shelved states or publish a second event.
 */
suspend fun ApplicationCall.handleShelveProject() {
    val projectId = getProjectId()
    val settings = settingsPath()
    handlePipeline<Project>(onSuccess = { redirectClientOrBrowser(settings) }) {
        val current = GetProjectStateStep.run(projectId)
        val target = ShelveTargetStep(current).run(Unit)
        changeProjectState(this@handleShelveProject, projectId, target, null)
    }
}

/** Where Shelve takes a project, or null when it cannot be shelved from [current]. The page offers Shelve exactly when this is not null. */
fun shelveTarget(current: ProjectState): ProjectState? = when (current) {
    ProjectState.PENDING, ProjectState.ACTIVE, ProjectState.PAUSED -> ProjectState.CANCELLED
    ProjectState.DONE -> ProjectState.ARCHIVED
    ProjectState.CANCELLED, ProjectState.ARCHIVED, ProjectState.DECOMMISSIONED -> null
}

internal data class ShelveTargetStep(val current: ProjectState) : Step<Unit, AppFailure.ValidationError, ProjectState> {
    override suspend fun process(input: Unit): Result<AppFailure.ValidationError, ProjectState> {
        val target = shelveTarget(current) ?: return Result.failure(
            AppFailure.ValidationError(
                listOf(ValidationFailure.CustomValidation("state", "A ${current.label.lowercase()} project can't be shelved."))
            )
        )
        return Result.success(target)
    }
}

/**
 * POST /worlds/{worldId}/projects/{projectId}/settings/decommission (MCO-732)
 *
 * Form param `reason`, optional, stored as `decommission_reason`. Only a Done farm can be
 * decommissioned; any other state is refused by the transition check.
 */
suspend fun ApplicationCall.handleDecommissionProject() {
    val parameters = receiveParameters()
    val projectId = getProjectId()
    val settings = settingsPath()
    handlePipeline<Project>(onSuccess = { redirectClientOrBrowser(settings) }) {
        val reason = ValidateStateReasonInputStep.run(parameters)
        changeProjectState(this@handleDecommissionProject, projectId, ProjectState.DECOMMISSIONED, reason)
    }
}

private fun ApplicationCall.settingsPath(): String =
    "/worlds/${getWorldId()}/projects/${getProjectId()}/settings"

/**
 * PATCH /worlds/{worldId}/projects/{projectId}/settings/storage-tracked
 *
 * Form param `tracked`: `true` to follow the chests, `false` to go back to typed counts. Answers
 * with the section, redrawn from what the database now holds.
 */
suspend fun ApplicationCall.handleSetStorageTracked() {
    val parameters = receiveParameters()
    val worldId = getWorldId()
    val projectId = getProjectId()

    handlePipeline(
        onSuccess = { tracking -> respondHtml(storageTrackingSectionHtml(worldId, projectId, tracking)) }
    ) {
        val tracked = ValidateStorageTrackedStep.run(parameters)
        SetStorageTrackedStep.run(SetStorageTrackedInput(projectId, tracked))
    }
}

private object ValidateStorageTrackedStep : Step<Parameters, AppFailure.ValidationError, Boolean> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, Boolean> =
        when (val value = input["tracked"]?.toBooleanStrictOrNull()) {
            null -> Result.failure(
                AppFailure.ValidationError(listOf(ValidationFailure.InvalidValue("tracked", listOf("true", "false"))))
            )
            else -> Result.success(value)
        }
}
