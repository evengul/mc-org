package app.mcorg.pipeline.project

import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

/**
 * `?oob=true` answers with the plan marked out of band, for a caller that refreshes it without
 * being its swap target: the content's own `productionsChanged` listener, after a production is
 * added, re-rated or removed in the Produces panel left open over it (MCO-604). The panel only
 * stays open for a plan that arrives that way.
 */
suspend fun ApplicationCall.handleGetDetailContent() =
    respondGatheringPlannerContent(
        outOfBand = request.queryParameters["oob"] == "true",
        arrange = request.queryParameters["arrange"] == "true",
    )

/**
 * Renders `#project-content` for the current project and sends it.
 *
 * Extracted from [handleGetDetailContent] so a mutation that changes what the *whole* plan says
 * can answer with the plan rather than with a patch of it — the farm-suggestion dismissal
 * (MCO-407) removes a roll-up line, a design row and a row badge in three different places at
 * once, and three out-of-band swaps of one decision is three chances to disagree.
 *
 * [derived] is a plan the caller already derived in this request, from [derivePlanForPage], so the
 * render does not derive it a second time (MCO-815). Pass it only when the caller's write is not an
 * input to derivation — a reorder, a dismissal — so the plan before the write is the plan after it.
 * Null means "not derived yet", which is different from a derived `Result.success(null)`, "nothing
 * to plan".
 */
suspend fun ApplicationCall.respondGatheringPlannerContent(
    outOfBand: Boolean = false,
    extra: String = "",
    /** Arrange mode of the PLAN panel (MCO-736): the task and gathering moves answer in it. */
    arrange: Boolean = false,
    derived: Result<AppFailure, GatheringPlan?>? = null,
    /** The `world` row, when the caller has already read it (MCO-822). */
    knownWorld: ProjectPageWorld? = null,
) {
    // There is one lens now (MCO-481), so `?lens=` is not read: an old link carrying one is
    // inert rather than an error.
    val region = loadPlannerRegion(getWorldId(), getProjectId(), derived, knownWorld) ?: return
    respondHtml(region.fragment(outOfBand = outOfBand, arrange = arrange) + extra)
}
