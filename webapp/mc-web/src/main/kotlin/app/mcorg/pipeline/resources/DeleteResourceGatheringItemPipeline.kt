package app.mcorg.pipeline.resources

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.pipeline.resources.commonsteps.GetResourceGatheringItemStep
import app.mcorg.presentation.templated.dsl.pages.resourceRemovedUndoToast
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getResourceGatheringId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

/**
 * Deletes a target and answers with the re-derived `#project-content`: the plan no longer asks for
 * it, so the breakdown changes along with the table, and with nothing left the plan's own empty
 * state is what renders (MCO-585). Both callers — the table's × and the panel's Remove — swap
 * `#project-content`, which also closes the panel on the resource that no longer exists.
 *
 * Neither asks first: removing a target is a reversible row action (tier 3, MCO-615), so the
 * answer carries an undo toast holding the row as it was, which `/restore` puts back.
 */
suspend fun ApplicationCall.handleDeleteResourceGatheringItem() {
    val worldId = this.getWorldId()
    val projectId = this.getProjectId()
    val resourceGatheringId = this.getResourceGatheringId()

    handlePipeline(
        onSuccess = { removed: ResourceGatheringItem ->
            val plan = listRerenderFragment(worldId, projectId) ?: return@handlePipeline
            respondHtml(plan + resourceRemovedUndoToast(worldId, projectId, removed))
        }
    ) {
        val removed = GetResourceGatheringItemStep.run(resourceGatheringId)
        DeleteResourceGatheringStep.run(resourceGatheringId)
        CacheManager.onResourceGatheringDeleted(projectId, resourceGatheringId)
        // A deleted target lowers or removes the clamp on a tracked count (MCO-540).
        FollowMeasurementStep.afterTargetsChanged(projectId)
        removed
    }
}

private object DeleteResourceGatheringStep : Step<Int, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Unit> {
        return DatabaseSteps.update<Int>(
            sql = SafeSQL.delete("DELETE FROM resource_gathering WHERE id = ?"),
            parameterSetter = { statement, taskId ->
                statement.setInt(1, taskId)
            }
        ).process(input).map { }
    }
}
