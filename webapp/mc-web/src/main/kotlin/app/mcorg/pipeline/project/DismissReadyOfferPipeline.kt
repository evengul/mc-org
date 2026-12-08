package app.mcorg.pipeline.project

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.pipeline.task.commonsteps.GetActionTasksForProjectStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.pipeline.resources.derivePlanForPage
import app.mcorg.pipeline.resources.commonsteps.GetProgressForProjectStep
import io.ktor.server.application.ApplicationCall

/**
 * POST /worlds/{worldId}/projects/{projectId}/plan/ready/dismiss — "Not yet" on the Ready to mark
 * done offer (MCO-737).
 *
 * Stores the signature of the facts the offer was made on, read here rather than sent by the
 * client: the answer is "not yet to *this*", and a new task or a changed quantity changes the
 * signature, which is what brings the offer back. Answers with the whole plan, because Next up
 * then goes back to saying what is left.
 */
suspend fun ApplicationCall.handleDismissReadyOffer() {
    val projectId = getProjectId()

    val project = when (val r = GetProjectByIdStep.process(projectId)) {
        is Result.Success -> r.value
        is Result.Failure -> return defaultHandleError(r.error)
    }
    val resources = when (val r = GetAllResourceGatheringItemsStep.process(projectId)) {
        is Result.Success -> r.value
        is Result.Failure -> return defaultHandleError(r.error)
    }
    val tasks = when (val r = GetActionTasksForProjectStep.process(projectId)) {
        is Result.Success -> r.value
        is Result.Failure -> return defaultHandleError(r.error)
    }
    // The totals the header's meter shows, so the offer is dismissed against what it was made on.
    // The signature is not an input to derivation, so the render reuses this plan.
    val plan = when (val r = derivePlanForPage(projectId, getWorldId())) {
        is Result.Success -> r.value
        is Result.Failure -> return defaultHandleError(r.error)
    }
    val progressMap = when (val r = GetProgressForProjectStep.process(projectId)) {
        is Result.Success -> r.value
        is Result.Failure -> return defaultHandleError(r.error)
    }
    val facts = ProjectReadiness.factsOf(resources, tasks, plan, progressMap)

    val saved = DatabaseSteps.update<String>(
        sql = SafeSQL.update("UPDATE projects SET ready_dismissed_signature = ? WHERE id = ?"),
        parameterSetter = { statement, signature ->
            statement.setString(1, signature)
            statement.setInt(2, project.id)
        },
    ).process(facts.signature)
    if (saved is Result.Failure) return defaultHandleError(saved.error)

    respondGatheringPlannerContent(derived = Result.success(plan))
}
