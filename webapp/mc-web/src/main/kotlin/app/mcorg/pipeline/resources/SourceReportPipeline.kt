package app.mcorg.pipeline.resources

import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.TargetTree
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.respondBadRequest
import app.mcorg.presentation.handler.respondRefusal
import app.mcorg.presentation.templated.dsl.itemKind
import app.mcorg.presentation.templated.dsl.pages.SourceReportStep
import app.mcorg.presentation.templated.dsl.pages.sourceReportForm
import app.mcorg.presentation.templated.dsl.pages.sourceReportSent
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/*
 * The report a player sends when the plan got a step wrong (MCO-249).
 *
 * The player says which step and what is wrong, and nothing else: the server re-derives the plan
 * and writes down the rest ([snapshotSourceReport]), so a report is reproducible without the
 * player describing their build, and cannot be made to say the plan did something it did not.
 *
 * Only reads the planner: the same derivation, overrides and cost model the drill view uses.
 */
private const val REPORT_NOT_IN_PLAN = "That step isn't part of this plan any more. Refresh the page and try again."

/** The plan for one drill target, as the drill view sees it. Null when there is no plan or no such target. */
private class ReportScope(val target: TargetTree, val overrides: PlanOverrides, val plan: GatheringPlan)

private suspend fun loadScope(projectId: Int, worldId: Int, targetItemId: String): ReportScope? {
    val plan = deriveOrNull(projectId, worldId) ?: return null
    val overrides = GetPlanOverridesStep.process(projectId).getOrNull() ?: PlanOverrides.NONE
    val target = plan.drillTreeFor(targetItemId, overrides) ?: return null
    return ReportScope(target, overrides, plan)
}

/** Every step of the chain once, in the order the drill draws them. */
private fun chainSteps(root: TargetTree): List<SourceReportStep> {
    val seen = LinkedHashMap<String, SourceReportStep>()
    fun walk(node: TargetTree) {
        if (node.item.id !in seen) seen[node.item.id] = SourceReportStep(node.item.id, itemKind(node.item.name).first)
        node.children.forEach { walk(it) }
    }
    walk(root)
    return seen.values.toList()
}

private fun ApplicationCall.targetItemId(): String =
    URLDecoder.decode(parameters["itemId"] ?: "", StandardCharsets.UTF_8)

/**
 * GET /worlds/{worldId}/projects/{projectId}/plan/chain/{itemId}/report?node={nodeId}
 *
 * The form, into the slot the Report button names. `node` is the step it opens on, the target
 * itself when absent.
 */
suspend fun ApplicationCall.handleGetSourceReportForm() {
    val worldId = getWorldId()
    val projectId = getProjectId()
    val targetItemId = targetItemId()
    val scope = loadScope(projectId, worldId, targetItemId) ?: run {
        respondRefusal(HttpStatusCode.Conflict, "Can't report this", REPORT_NOT_IN_PLAN, "source-report-stale")
        return
    }
    val steps = chainSteps(scope.target)
    val nodeId = request.queryParameters["node"]?.takeIf { id -> steps.any { it.itemId == id } } ?: scope.target.item.id
    respondHtml(sourceReportForm(worldId, projectId, targetItemId, steps, selectedItemId = nodeId))
}

/**
 * POST /worlds/{worldId}/projects/{projectId}/plan/chain/{itemId}/report
 *
 * Form params: `node` (the step's item id), `kind` ([SourceReportKind] name), `note` (optional).
 * Answers with the thanks line in place of the form.
 */
suspend fun ApplicationCall.handleSubmitSourceReport() {
    val worldId = getWorldId()
    val projectId = getProjectId()
    val user = getUser()
    val targetItemId = targetItemId()

    val params = receiveParameters()
    val nodeId = params["node"]
    if (nodeId.isNullOrBlank()) {
        respondBadRequest()
        return
    }
    val kind = params["kind"]?.let { name -> SourceReportKind.entries.firstOrNull { it.name == name } }
    val note = params["note"]?.trim()?.ifEmpty { null }

    val failures = buildList {
        if (kind == null) add(ValidationFailure.CustomValidation("kind", "Choose what is wrong with this step."))
        if (note != null && note.length > SOURCE_REPORT_NOTE_MAX) {
            add(ValidationFailure.CustomValidation("note", "Keep the note under $SOURCE_REPORT_NOTE_MAX characters."))
        }
    }
    if (failures.isNotEmpty()) {
        defaultHandleError(AppFailure.ValidationError(failures))
        return
    }

    val scope = loadScope(projectId, worldId, targetItemId)
    val node = scope?.let { findNodeById(it.target, nodeId) }
    if (scope == null || node == null) {
        respondRefusal(HttpStatusCode.Conflict, "Can't report this", REPORT_NOT_IN_PLAN, "source-report-stale")
        return
    }

    val version = when (val r = GetWorldVersionStep.process(worldId)) {
        is Result.Success -> r.value
        is Result.Failure -> {
            defaultHandleError(r.error)
            return
        }
    }
    val (graph, model) = graphAndCostModel(worldId, projectId) ?: (null to null)
    val snapshot = snapshotSourceReport(
        minecraftVersion = version,
        targetItemId = targetItemId,
        node = node,
        overrides = scope.overrides,
        assumptions = scope.plan.assumptions,
        graph = graph,
        model = model,
    )

    val input = SaveSourceReportInput(worldId, projectId, user.id, kind!!, note, snapshot)
    when (val r = SaveSourceReportStep.process(input)) {
        is Result.Success -> respondHtml(sourceReportSent(itemKind(node.item.name).first, r.value))
        is Result.Failure -> defaultHandleError(r.error)
    }
}
