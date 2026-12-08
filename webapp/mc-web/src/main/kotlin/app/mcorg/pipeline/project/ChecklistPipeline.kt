package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.minecraft.stackSizesForWorld
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.pipeline.resources.GetProjectMeasurementsStep
import app.mcorg.pipeline.resources.ProjectMeasurements
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.pipeline.resources.commonsteps.UpsertProgressByItemInput
import app.mcorg.pipeline.resources.commonsteps.UpsertProgressByItemStep
import app.mcorg.pipeline.resources.derivePlanForPage
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.pages.checklistFragment
import app.mcorg.presentation.templated.dsl.pages.checklistLines
import app.mcorg.presentation.templated.dsl.pages.checklistTickFragment
import app.mcorg.presentation.templated.dsl.pages.checklistPage
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.getWorldName
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/** Edit mode is `?edit=1` on the page's own URL, so a reload and a shared link keep it. */
private fun String?.hasEditFlag(): Boolean =
    this?.substringAfter('?', "")?.split('&')?.contains("edit=1") == true

/**
 * Whether the request came from the checklist page. Every resource change answers with the
 * project page's `#project-content`; from here it has to answer with the checklist instead, and
 * htmx names the page it is on in `HX-Current-URL`.
 */
internal fun ApplicationCall.isFromChecklist(): Boolean =
    request.headers["HX-Current-URL"]?.substringBefore('?')?.trimEnd('/')?.endsWith("/checklist") == true

private fun ApplicationCall.editingFromCurrentUrl(): Boolean = request.headers["HX-Current-URL"].hasEditFlag()

/** What the checklist is drawn from. */
private data class ChecklistData(
    val project: Project,
    val resources: List<ResourceGatheringItem>,
    val plan: GatheringPlan?,
    val measurements: ProjectMeasurements,
)

/**
 * Loads the checklist's data for the page and the swap alike, or null when a read failed (the error
 * is already sent). A failed read is an error, not an empty list. The plan is for the edit table's
 * grouping only; a failed plan derivation just leaves it ungrouped.
 */
private suspend fun ApplicationCall.loadChecklist(worldId: Int, projectId: Int, editing: Boolean): ChecklistData? {
    val project = when (val r = GetProjectByIdStep.process(projectId)) {
        is Result.Success -> r.value
        is Result.Failure -> {
            defaultHandleError(r.error)
            return null
        }
    }
    val resources = when (val r = GetAllResourceGatheringItemsStep.process(projectId)) {
        is Result.Success -> r.value
        is Result.Failure -> {
            defaultHandleError(r.error)
            return null
        }
    }
    val plan = if (editing) derivePlanForPage(projectId, worldId).getOrNull() else null
    val measurements = GetProjectMeasurementsStep.process(projectId).getOrNull() ?: ProjectMeasurements.NONE
    return ChecklistData(project, resources, plan, measurements)
}

/** The checklist as a swap response, or null when the project could not be loaded (error already sent). */
internal suspend fun ApplicationCall.checklistFragmentFor(
    worldId: Int,
    projectId: Int,
    editing: Boolean = editingFromCurrentUrl(),
    outOfBand: Boolean = false,
): String? {
    val data = loadChecklist(worldId, projectId, editing) ?: return null
    return checklistFragment(data.project, data.resources, data.plan, data.measurements, stackSizesForWorld(worldId), editing, outOfBand)
}

/** GET /worlds/{w}/projects/{p}/checklist[?edit=1]: the page, or just its swap target for htmx. */
suspend fun ApplicationCall.handleGetChecklist() {
    val worldId = getWorldId()
    val projectId = getProjectId()
    val editing = request.queryParameters["edit"] == "1"

    if (request.headers["HX-Request"] == "true") {
        respondHtml(checklistFragmentFor(worldId, projectId, editing) ?: return)
        return
    }

    val data = loadChecklist(worldId, projectId, editing) ?: return
    respondHtml(
        checklistPage(getUser(), data.project, getWorldName(worldId), data.resources, data.plan, data.measurements, stackSizesForWorld(worldId), editing)
    )
}

/**
 * PATCH /worlds/{w}/projects/{p}/checklist/tick
 *
 * Form: `itemId`, and `ticked=true` when the box is now checked (a cleared box sends nothing).
 * A tick is the plan's "Mark line done": the line's progress is set to its target, and an untick
 * reopens it at zero. Nothing is stored that the plan does not already store. The target comes
 * from the stored resource, never from the form.
 */
suspend fun ApplicationCall.handleTickChecklistLine() {
    val params = receiveParameters()
    val worldId = getWorldId()
    val projectId = getProjectId()

    handlePipeline(
        onSuccess = { ticked: TickedLine ->
            respondHtml(checklistTickFragment(worldId, projectId, ticked.line, ticked.lines, stackSizesForWorld(worldId)))
        }
    ) {
        val input = ValidateTickInputStep.run(params)
        val resources = GetAllResourceGatheringItemsStep.run(projectId)
        val line = FindTickLineStep.run(TickLineQuery(resources, input.itemId))
        val delta = if (input.ticked) line.required - line.collected else -line.collected
        if (delta != 0) {
            UpsertProgressByItemStep.run(UpsertProgressByItemInput(projectId, line.itemId, delta, line.required.toLong()))
        }
        // The write sets the line's progress to exactly this, so it is applied here rather than
        // read back: the answer is the line and the heading's count, nothing else (MCO-817).
        val collected = line.collected + delta
        val lines = checklistLines(resources).map { if (it.itemId == line.itemId) it.copy(collected = collected) else it }
        TickedLine(line.copy(collected = collected), lines)
    }
}

/** A ticked line after the write, and every line of the checklist with it applied. */
internal data class TickedLine(val line: ResourceGatheringItem, val lines: List<ResourceGatheringItem>)

internal data class TickInput(val itemId: String, val ticked: Boolean)

internal object ValidateTickInputStep : Step<Parameters, AppFailure.ValidationError, TickInput> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, TickInput> {
        val itemId = input["itemId"]?.takeIf { it.isNotBlank() }
            ?: return Result.failure(AppFailure.ValidationError(listOf(ValidationFailure.MissingParameter("itemId"))))
        return Result.success(TickInput(itemId, input["ticked"] == "true"))
    }
}

/** The line a tick is for: a resource of this project that is on the list (not ignored). */
internal data class TickLineQuery(val resources: List<ResourceGatheringItem>, val itemId: String)

internal object FindTickLineStep : Step<TickLineQuery, AppFailure, ResourceGatheringItem> {
    override suspend fun process(input: TickLineQuery): Result<AppFailure, ResourceGatheringItem> =
        input.resources.firstOrNull { it.itemId == input.itemId && !it.ignored && it.required > 0 }
            ?.let { Result.success(it) }
            ?: Result.failure(AppFailure.ValidationError(listOf(ValidationFailure.InvalidValue("itemId"))))
}
