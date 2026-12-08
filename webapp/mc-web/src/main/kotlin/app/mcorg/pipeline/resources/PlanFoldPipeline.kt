package app.mcorg.pipeline.resources

import app.mcorg.domain.model.world.World
import app.mcorg.engine.plan.ActivityGroup
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.minecraft.isRenewableInWorld
import app.mcorg.pipeline.minecraft.stackSizesForWorld
import app.mcorg.pipeline.resources.commonsteps.GetProgressForProjectStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.templated.dsl.pages.PlanFold
import app.mcorg.presentation.templated.dsl.pages.foldedChipStates
import app.mcorg.presentation.templated.dsl.pages.smallJobChipHtml
import app.mcorg.presentation.templated.dsl.pages.workRowStateOf
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondEmptyHtml
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import io.ktor.server.util.getOrFail

/**
 * GET /worlds/{worldId}/projects/{projectId}/plan/fold/{key}
 *
 * The chips of one "N more" fold, fetched the first time it opens (MCO-819). They land inside the
 * fold's `smallJobChips` box, in place of its placeholder, so each one still swaps only itself when
 * ticked.
 *
 * The chips are drawn from the plan as it is now, with the inputs the page itself reads: the same
 * progress, chest counts and farm-scale badges, and the same farm roles in a Collect block. A fold
 * the plan no longer has (its lines logged or removed since the page loaded) is answered empty: it
 * holds nothing now, and an error status would be dropped by htmx without a trace.
 */
suspend fun ApplicationCall.handleGetPlanFold() {
    val worldId = getWorldId()
    val projectId = getProjectId()
    val fold = PlanFold.parse(parameters.getOrFail("key"))
    if (fold == null) {
        respondEmptyHtml()
        return
    }

    val plan = when (val r = derivePlanForPage(projectId, worldId)) {
        is Result.Success -> r.value
        is Result.Failure -> {
            defaultHandleError(r.error)
            return
        }
    }
    if (plan == null) {
        respondEmptyHtml()
        return
    }

    val progress = GetProgressForProjectStep.process(projectId).getOrNull() ?: emptyMap()
    val threshold = GetFarmScaleThresholdStep.process(worldId).getOrNull() ?: World.DEFAULT_FARM_SCALE_THRESHOLD
    val farmScaleIds = FarmScaleDemands.itemIdsIn(plan, threshold, farmDismissalsFor(worldId).itemIds(), isRenewableInWorld(worldId))
    val measurements = GetProjectMeasurementsStep.process(projectId).getOrNull() ?: ProjectMeasurements.NONE
    val stackSizes = stackSizesForWorld(worldId)
    val nodeIngredients = buildNodeIngredients(plan)
    val feedsLabels = buildFeedsLabels(plan)
    // Only a Collect fold needs to know which farm supplies what.
    // Collect's own strip holds only the lines no farm block draws, so it needs them too.
    val needsRuns = fold is PlanFold.Collect || (fold as PlanFold.Strip).group == ActivityGroup.COLLECT_SUPPLIED
    val farmRuns = if (needsRuns) FarmRuns.forPlan(worldId, projectId, plan, progress) else emptyList()

    val chips = foldedChipStates(fold, plan, farmRuns) {
        workRowStateOf(it, progress, nodeIngredients, feedsLabels, farmScaleIds, measurements, stackSizes)
    }
    if (chips == null) {
        respondEmptyHtml()
        return
    }
    respondHtml(chips.joinToString("") { smallJobChipHtml(worldId, projectId, it) })
}
