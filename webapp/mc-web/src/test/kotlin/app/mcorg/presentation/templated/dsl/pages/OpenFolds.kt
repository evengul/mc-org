package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.world.World
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.FarmScaleDemands
import app.mcorg.pipeline.resources.buildFeedsLabels
import app.mcorg.pipeline.resources.buildNodeIngredients

/**
 * A rendered project page with every "N more" fold opened, as htmx would leave it: each fold's
 * placeholder replaced by what `GET /plan/fold/{key}` answers for the same plan (MCO-819).
 *
 * For a page rendered with no progress, chest counts or farm runs, and with every item renewable,
 * which is what the page tests here render.
 */
internal fun openFolds(html: String, worldId: Int, projectId: Int, plan: GatheringPlan): String {
    val farmScaleIds = FarmScaleDemands.itemIdsIn(plan, World.DEFAULT_FARM_SCALE_THRESHOLD, emptySet()) { true }
    val nodeIngredients = buildNodeIngredients(plan)
    val feedsLabels = buildFeedsLabels(plan)
    val placeholder = Regex("""<div hx-get="/worlds/$worldId/projects/$projectId/plan/fold/([^"]+)"[^>]*></div>""")
    return placeholder.replace(html) { match ->
        val fold = requireNotNull(PlanFold.parse(match.groupValues[1])) { "a placeholder names no fold: ${match.value}" }
        val chips = requireNotNull(foldedChipStates(fold, plan, emptyList()) {
            workRowStateOf(it, emptyMap(), nodeIngredients, feedsLabels, farmScaleIds, stackSizes = StackSizes.UNKNOWN)
        }) { "the plan has no fold ${fold.key}" }
        chips.joinToString("") { smallJobChipHtml(worldId, projectId, it) }
    }
}
