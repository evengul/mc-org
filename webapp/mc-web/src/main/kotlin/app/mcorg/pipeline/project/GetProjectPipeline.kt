package app.mcorg.pipeline.project

import app.mcorg.pipeline.minecraft.stackSizesForWorld
import app.mcorg.pipeline.minecraft.isRenewableInWorld
import app.mcorg.domain.model.user.Role
import app.mcorg.engine.plan.TargetTree
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.pipeline.world.settings.general.versionGapsForPlan
import app.mcorg.pipeline.resources.GetProjectMeasurementsStep
import app.mcorg.pipeline.resources.ProjectMeasurements
import app.mcorg.domain.model.world.World
import app.mcorg.pipeline.resources.GetFarmScaleThresholdStep
import app.mcorg.pipeline.resources.FarmRuns
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.resources.farmDismissalsFor
import app.mcorg.pipeline.resources.farmSuggestionsFor
import app.mcorg.pipeline.resources.itemIds
import app.mcorg.pipeline.resources.derivePlanForPage
import app.mcorg.pipeline.resources.pendingFarmSuppliesFor
import app.mcorg.pipeline.resources.prerequisiteFarmsFor
import app.mcorg.pipeline.resources.GetPlanOverridesStep
import app.mcorg.pipeline.resources.buildCandidateCounts
import app.mcorg.pipeline.resources.buildNodeIngredients
import app.mcorg.pipeline.resources.drillFocusFor
import app.mcorg.pipeline.resources.drillTreeFor
import app.mcorg.pipeline.resources.getGraphForWorld
import app.mcorg.pipeline.project.resources.GetProductionsViewStep
import app.mcorg.presentation.templated.dsl.pages.ProductionsView
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.pipeline.resources.commonsteps.GetProgressForProjectStep
import app.mcorg.pipeline.task.commonsteps.GetActionTasksForProjectStep
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.templated.dsl.pages.projectDetailPage
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.getWorldName
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

suspend fun ApplicationCall.handleGetProject() {
    val user = getUser()
    val worldId = getWorldId()
    val projectId = getProjectId()

    val project = when (val result = GetProjectByIdStep.process(projectId)) {
        is Result.Success -> result.value
        is Result.Failure -> {
            defaultHandleError(result.error)
            return
        }
    }

    // There is one lens now (MCO-481), so `?lens=` is deliberately not read: a stale link
    // carrying ?lens=next or a saved "plan" preference is inert rather than an error.

    val resources = GetAllResourceGatheringItemsStep.process(projectId).getOrNull() ?: emptyList()

    val productions = (GetProductionsViewStep.process(projectId).getOrNull() ?: ProductionsView(emptyList()))
        .withUsesIfBuilt(project)

    val tasks = when (val result = GetActionTasksForProjectStep.process(projectId)) {
        is Result.Success -> result.value
        is Result.Failure -> {
            defaultHandleError(result.error)
            return
        }
    }

    // Derive the gathering plan — no plan renders the fallback state (see derivePlanForPage)
    val plan = when (val result = derivePlanForPage(projectId, worldId)) {
        is Result.Success -> result.value
        is Result.Failure -> {
            defaultHandleError(result.error)
            return
        }
    }

    val isAdmin = ValidateWorldMemberRole<Unit>(user, Role.ADMIN, worldId).process(Unit) is Result.Success

    val worldName = getWorldName(worldId)

    // Load persisted progress for all items in the project (covers derived activities too)
    val progressMap = GetProgressForProjectStep.process(projectId).getOrNull() ?: emptyMap()

    // Two different questions, deliberately two sources (MCO-461):
    //  - what the world already covers, for suppressing a suggestion (#417) — no threshold,
    //    because a farm that covers an item makes a second design for it pointless at any size
    //  - what this project *waits on*, for the prerequisite line — thresholded and
    //    cycle-ordered, because that is an ordering claim and shares the roadmap's rules
    val coveredByPlannedFarms = pendingFarmSuppliesFor(worldId, projectId, plan)
    val prerequisiteFarms = prerequisiteFarmsFor(worldId, projectId)

    // The world's "worth a farm" line (MCO-401). Falls back to the default rather than
    // failing the page: a missing marker beats a missing plan.
    val farmScaleThreshold = GetFarmScaleThresholdStep.process(worldId).getOrNull()
        ?: World.DEFAULT_FARM_SCALE_THRESHOLD

    // Designs in the bank that answer this plan's demand (MCO-294). Scoped to the viewer,
    // because the bank is public ideas plus their own — a shared computation would show one
    // user another's private designs.
    // What this world has decided against farming (MCO-407), shared by the suggestion match and
    // the roll-up so the two cannot contradict each other on one page.
    val farmDismissals = farmDismissalsFor(worldId)

    val farmSuggestions = farmSuggestionsFor(
        plan, farmScaleThreshold, user.id, projectId, worldId, coveredByPlannedFarms,
        project.importedFromIdea?.id, farmDismissals.itemIds(),
    )

    // ?drill=<item> deep-links into a target's chain so reload/share lands on the drill,
    // not the plan. Resolves only when the plan derives and the item is an actual target;
    // otherwise falls through to the normal lens render.
    val drillItemId = request.queryParameters["drill"]
        ?.let { URLDecoder.decode(it, StandardCharsets.UTF_8) }
        ?.takeIf { it.isNotBlank() }
    // A tag id (the "Answered for you" links) lands on the member it was answered with (MCO-699),
    // which needs the overrides before the tree rather than after it.
    val drillOverrides = if (drillItemId != null && plan != null) GetPlanOverridesStep.process(projectId).getOrNull() ?: PlanOverrides.NONE else PlanOverrides.NONE
    val drillTarget: TargetTree? = drillItemId?.let { plan?.drillTreeFor(it, drillOverrides) }
    val drillFocusId = drillItemId?.let { plan?.drillFocusFor(it, drillOverrides) ?: it }
    val drillGraph = if (drillTarget != null) getGraphForWorld(worldId) else null
    val drillCandidateCounts = if (drillTarget != null) buildCandidateCounts(drillTarget, drillGraph) else emptyMap()
    val drillNodeIngredients = if (drillTarget != null && plan != null) buildNodeIngredients(plan) else emptyMap()

    val versionGaps = versionGapsForPlan(projectId, plan)
    // What the tagged chests hold (MCO-539). One indexed read of the materialised rollup; empty
    // where nothing is tagged, which is what keeps the column blank rather than apologetic.
    val measurements = (GetProjectMeasurementsStep.process(projectId).getOrNull() ?: ProjectMeasurements.NONE)
    // Which farm supplies each Collect line and how long it runs (MCO-604).
    val farmRuns = FarmRuns.forPlan(worldId, projectId, plan, progressMap)
    // A running farm's page says what to set it to (MCO-605). Only a DONE farm supplies, so only
    // its page asks; failing to load it leaves the section out rather than failing the page.
    val farmAsks = if (project.state == ProjectState.DONE && productions.suppliedItems.isNotEmpty()) {
        FarmAsks.load(worldId, projectId, project.name).getOrNull()
    } else {
        null
    }

    respondHtml(
        projectDetailPage(
            user, project, worldName, resources, tasks,
            isWorldAdmin = isAdmin, plan = plan, progressMap = progressMap,
            measurements = measurements,
            productions = productions,
            pendingFarms = prerequisiteFarms,
            drillTarget = drillTarget, drillCandidateCounts = drillCandidateCounts,
            drillNodeIngredients = drillNodeIngredients, drillHighlightItemId = drillFocusId,
            drillOverrides = drillOverrides, drillGraph = drillGraph,
            farmScaleThreshold = farmScaleThreshold,
            farmSuggestions = farmSuggestions,
            versionGaps = versionGaps,
            farmDismissals = farmDismissals,
            farmRuns = farmRuns,
            farmAsks = farmAsks,
            isRenewable = isRenewableInWorld(worldId),
            stackSizes = stackSizesForWorld(worldId),
        )
    )
}
