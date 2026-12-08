package app.mcorg.pipeline.project

import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.TargetTree
import app.mcorg.pipeline.resources.GetPlanOverridesStep
import app.mcorg.pipeline.resources.buildCandidateCounts
import app.mcorg.pipeline.resources.buildNodeIngredients
import app.mcorg.pipeline.resources.drillFocusFor
import app.mcorg.pipeline.resources.drillTreeFor
import app.mcorg.pipeline.resources.getGraphForWorld
import app.mcorg.presentation.templated.dsl.pages.projectDetailPage
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.getWorldName
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * The project page: the planner region ([loadPlannerRegion], whose reads go out in waves) inside
 * the page, and the drill a `?drill=` link lands on.
 */
suspend fun ApplicationCall.handleGetProject() {
    val user = getUser()
    val worldId = getWorldId()
    val projectId = getProjectId()

    // There is one lens now (MCO-481), so `?lens=` is deliberately not read: a stale link
    // carrying ?lens=next or a saved "plan" preference is inert rather than an error.
    val region = loadPlannerRegion(worldId, projectId) ?: return
    val plan = region.plan

    // ?drill=<item> deep-links into a target's chain so reload/share lands on the drill,
    // not the plan. Resolves only when the plan derives and the item is an actual target;
    // otherwise falls through to the normal lens render.
    val drillItemId = request.queryParameters["drill"]
        ?.let { URLDecoder.decode(it, StandardCharsets.UTF_8) }
        ?.takeIf { it.isNotBlank() }
    // A tag id (the "Answered for you" links) lands on the member it was answered with (MCO-699),
    // which needs the overrides before the tree rather than after it.
    val drillOverrides = if (drillItemId != null && plan != null) {
        GetPlanOverridesStep.process(projectId).getOrNull() ?: PlanOverrides.NONE
    } else {
        PlanOverrides.NONE
    }
    val drillTarget: TargetTree? = drillItemId?.let { plan?.drillTreeFor(it, drillOverrides) }
    val drillFocusId = drillItemId?.let { plan?.drillFocusFor(it, drillOverrides) ?: it }
    val drillGraph = if (drillTarget != null) getGraphForWorld(worldId) else null
    val drillCandidateCounts = if (drillTarget != null) buildCandidateCounts(drillTarget, drillGraph) else emptyMap()
    val drillNodeIngredients = if (drillTarget != null && plan != null) buildNodeIngredients(plan) else emptyMap()

    respondHtml(
        projectDetailPage(
            user, region.project, region.world?.name ?: getWorldName(worldId), region.resources, region.tasks,
            isWorldAdmin = region.isWorldAdmin, plan = plan, progressMap = region.progressMap,
            measurements = region.measurements,
            productions = region.productions,
            pendingFarms = region.prerequisiteFarms,
            drillTarget = drillTarget, drillCandidateCounts = drillCandidateCounts,
            drillNodeIngredients = drillNodeIngredients, drillHighlightItemId = drillFocusId,
            drillOverrides = drillOverrides, drillGraph = drillGraph,
            farmScaleThreshold = region.farmScaleThreshold,
            farmSuggestions = region.farmSuggestions,
            versionGaps = region.versionGaps,
            farmDismissals = region.farmDismissals,
            farmRuns = region.farmRuns,
            farmAsks = region.farmAsks,
            isRenewable = region.isRenewable,
            stackSizes = region.stackSizes,
        )
    )
}
