package app.mcorg.pipeline.project

import app.mcorg.pipeline.minecraft.stackSizesForWorld
import app.mcorg.pipeline.minecraft.isRenewableInWorld
import app.mcorg.domain.model.user.Role
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.domain.model.world.World
import app.mcorg.pipeline.resources.GetFarmScaleThresholdStep
import app.mcorg.pipeline.resources.FarmRuns
import app.mcorg.pipeline.resources.farmDismissalsFor
import app.mcorg.pipeline.resources.farmSuggestionsFor
import app.mcorg.pipeline.resources.itemIds
import app.mcorg.pipeline.resources.derivePlanForPage
import app.mcorg.pipeline.resources.pendingFarmSuppliesFor
import app.mcorg.pipeline.resources.prerequisiteFarmsFor
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.pipeline.resources.commonsteps.GetProgressForProjectStep
import app.mcorg.pipeline.task.commonsteps.GetActionTasksForProjectStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.templated.dsl.pages.gatheringPlannerFragment
import app.mcorg.pipeline.world.settings.general.versionGapsForPlan
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.pipeline.resources.GetProjectMeasurementsStep
import app.mcorg.pipeline.resources.ProjectMeasurements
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
) {
    val worldId = getWorldId()
    val projectId = getProjectId()
    // There is one lens now (MCO-481), so `?lens=` is not read: an old link carrying one is
    // inert rather than an error.

    val project = when (val result = GetProjectByIdStep.process(projectId)) {
        is Result.Success -> result.value
        is Result.Failure -> {
            defaultHandleError(result.error)
            return
        }
    }

    val resources = GetAllResourceGatheringItemsStep.process(projectId).getOrNull() ?: emptyList()
    val tasks = when (val result = GetActionTasksForProjectStep.process(projectId)) {
        is Result.Success -> result.value
        is Result.Failure -> {
            defaultHandleError(result.error)
            return
        }
    }

    // Derive the gathering plan. A null plan renders the definition/empty fallback state
    // instead of grouped activity sections (see derivePlanForPage).
    val plan = when (val result = derived ?: derivePlanForPage(projectId, worldId)) {
        is Result.Success -> result.value
        is Result.Failure -> {
            defaultHandleError(result.error)
            return
        }
    }

    // Load persisted progress for all items in the project (covers derived activities too)
    val progressMap = GetProgressForProjectStep.process(projectId).getOrNull() ?: emptyMap()

    // Two different questions, deliberately two sources (MCO-461):
    //  - what the world already covers, for suppressing a suggestion (#417) — no threshold,
    //    because a farm that covers an item makes a second design for it pointless at any size
    //  - what this project *waits on*, for the prerequisite line — thresholded and
    //    cycle-ordered, because that is an ordering claim and shares the roadmap's rules
    val coveredByPlannedFarms = pendingFarmSuppliesFor(worldId, projectId, plan)
    val prerequisiteFarms = prerequisiteFarmsFor(worldId, projectId)

    // Same fallback as the full page (MCO-401): the lens fragment must not silently drop the
    // farm-scale roll-up, or switching lens would look like the markers disappeared.
    val farmScaleThreshold = GetFarmScaleThresholdStep.process(worldId).getOrNull()
        ?: World.DEFAULT_FARM_SCALE_THRESHOLD

    // What this world has decided against farming (MCO-407). Read once and handed to both the
    // suggestion match and the roll-up, so the panel cannot hide a line and still offer a design
    // for it.
    val dismissals = farmDismissalsFor(worldId)

    // Same reason the threshold is here (MCO-401): switching lens must not look like the
    // suggestions disappeared.
    val farmSuggestions = farmSuggestionsFor(
        plan, farmScaleThreshold, getUser().id, projectId, worldId, coveredByPlannedFarms,
        project.importedFromIdea?.id, dismissals.itemIds(),
    )

    // The roll-up's threshold is a link to world settings for admins only, so the fragment
    // needs the same role answer the full page computes.
    val isAdmin = ValidateWorldMemberRole<Unit>(getUser(), Role.ADMIN, worldId).process(Unit) is Result.Success

    val built = builtExtrasFor(project)

    respondHtml(
        gatheringPlannerFragment(
            project, resources, tasks, plan, progressMap,
            // The fragment swaps the same table the full page renders, so it has to carry the
            // measurements too — otherwise the Chests column empties itself on every re-render.
            (GetProjectMeasurementsStep.process(projectId).getOrNull() ?: ProjectMeasurements.NONE),
            prerequisiteFarms, farmScaleThreshold,
            farmSuggestions, versionGapsForPlan(projectId, plan), isAdmin, dismissals,
            FarmRuns.forPlan(worldId, projectId, plan, progressMap),
            isRenewableInWorld(worldId),
            stackSizesForWorld(worldId),
            outOfBand = outOfBand,
            arrange = arrange,
            productions = built.productions, farmAsks = built.asks,
        ) + extra
    )
}
