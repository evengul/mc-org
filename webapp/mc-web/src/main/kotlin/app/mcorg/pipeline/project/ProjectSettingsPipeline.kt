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
 * CANCELLED where the project's state allows it (it was never finished), ARCHIVED where it does not
 * (a Done farm that is put away). Either way it lands under Shelved on the roadmap, and "Take off
 * the shelf" is a transition back to PENDING from both. A project already shelved, or one
 * with no way to either state, is refused by the same transition check the inline editor uses.
 */
suspend fun ApplicationCall.handleShelveProject() {
    val projectId = getProjectId()
    val settings = settingsPath()
    handlePipeline<Project>(onSuccess = { redirectClientOrBrowser(settings) }) {
        val current = GetProjectStateStep.run(projectId)
        changeProjectState(this@handleShelveProject, projectId, shelveTarget(current), null)
    }
}

/** CANCELLED where allowed, else ARCHIVED; a state that allows neither falls through to the transition refusal. */
internal fun shelveTarget(current: ProjectState): ProjectState =
    if (current.canTransitionTo(ProjectState.CANCELLED)) ProjectState.CANCELLED else ProjectState.ARCHIVED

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
