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
import app.mcorg.pipeline.resources.FarmRuns
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.resources.farmDismissalsFor
import app.mcorg.pipeline.resources.farmSuggestionsFor
import app.mcorg.pipeline.resources.itemIds
import app.mcorg.pipeline.resources.GatheringPlanInput
import app.mcorg.pipeline.resources.GenerateGatheringPlanStep
import app.mcorg.pipeline.resources.GetDemandStateStep
import app.mcorg.pipeline.resources.PreloadedPlanInputs
import app.mcorg.pipeline.minecraft.isRenewableInVersion
import app.mcorg.pipeline.minecraft.stackSizesForVersion
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

/**
 * The project page.
 *
 * Its reads go out in three waves rather than one after another (MCO-814), because nearly all of
 * them depend on nothing but the two ids:
 *
 * 1. The demand state, alone: the plan derivation stores its result only if that generation is
 *    unchanged since before its inputs were read (MCO-584), so nothing the derivation is handed may
 *    be read ahead of it.
 * 2. Everything keyed by the ids alone, together, including the one read of the `world` row.
 * 3. Once the world row and the project's rows are in, the derivation (handed both), and the two
 *    lookups keyed by the version. Then what needs the plan, or the demand it stores.
 *
 * The waves hold several pooled connections at once for a shorter time. That shortens one page; it
 * does not let the pool serve more pages a second, which only fewer statements do.
 */
suspend fun ApplicationCall.handleGetProject() {
    val user = getUser()
    val worldId = getWorldId()
    val projectId = getProjectId()

    // 1.
    val demandState = GetDemandStateStep(projectId).process(Unit).getOrNull()

    coroutineScope {
        // 2.
        val projectRead = async { GetProjectByIdStep.process(projectId) }
        val worldRead = async { GetProjectPageWorldStep.process(worldId) }
        val resourcesRead = async { GetAllResourceGatheringItemsStep.process(projectId) }
        val productionsRead = async { GetProductionsViewStep.process(projectId) }
        val tasksRead = async { GetActionTasksForProjectStep.process(projectId) }
        val isAdminRead = async { ValidateWorldMemberRole<Unit>(user, Role.ADMIN, worldId).process(Unit) is Result.Success }
        // Load persisted progress for all items in the project (covers derived activities too)
        val progressRead = async { GetProgressForProjectStep.process(projectId).getOrNull() ?: emptyMap() }
        // What this world has decided against farming (MCO-407), shared by the suggestion match and
        // the roll-up so the two cannot contradict each other on one page.
        val farmDismissalsRead = async { farmDismissalsFor(worldId) }
        // What the tagged chests hold (MCO-539). One indexed read of the materialised rollup; empty
        // where nothing is tagged, which is what keeps the column blank rather than apologetic.
        val measurementsRead = async {
            GetProjectMeasurementsStep.process(projectId).getOrNull() ?: ProjectMeasurements.NONE
        }

        // 3. A world row that could not be read leaves the derivation to read it itself, so a
        // failure there fails or empties the plan exactly as it did before. Same for the rows: a
        // failed read must not reach the derivation as "no targets", which it would store.
        val world = worldRead.await().getOrNull()
        val resources = resourcesRead.await()
        val preloaded = world?.version?.let { version ->
            resources.getOrNull()?.let { items ->
                PreloadedPlanInputs(demandState, version, world.woodSpecies, items)
            }
        }
        // Derive the gathering plan — no plan renders the fallback state (see derivePlanForPage,
        // whose mapping this repeats so that it can hand the derivation what was read above).
        val planRead = async {
            when (val r = GenerateGatheringPlanStep.process(GatheringPlanInput(projectId, worldId, preloaded = preloaded))) {
                is Result.Success -> Result.success(r.value)
                is Result.Failure -> when (r.error) {
                    is AppFailure.ValidationError, is AppFailure.DatabaseError.NotFound -> Result.success(null)
                    else -> Result.failure(r.error)
                }
            }
        }
        val isRenewableRead = async {
            if (world != null) isRenewableInVersion(world.version) else isRenewableInWorld(worldId)
        }
        val stackSizesRead = async {
            if (world != null) stackSizesForVersion(world.version) else stackSizesForWorld(worldId)
        }

        // Failures are reported in the order they were before the reads went out together.
        val project = when (val result = projectRead.await()) {
            is Result.Success -> result.value
            is Result.Failure -> {
                defaultHandleError(result.error)
                return@coroutineScope
            }
        }

        // There is one lens now (MCO-481), so `?lens=` is deliberately not read: a stale link
        // carrying ?lens=next or a saved "plan" preference is inert rather than an error.

        val productions = (productionsRead.await().getOrNull() ?: ProductionsView(emptyList()))
            .withUsesIfBuilt(project)

        val tasks = when (val result = tasksRead.await()) {
            is Result.Success -> result.value
            is Result.Failure -> {
                defaultHandleError(result.error)
                return@coroutineScope
            }
        }

        val plan: GatheringPlan? = when (val result = planRead.await()) {
            is Result.Success -> result.value
            is Result.Failure -> {
                defaultHandleError(result.error)
                return@coroutineScope
            }
        }

        val progressMap = progressRead.await()

        // The world's "worth a farm" line (MCO-401). Falls back to the default rather than
        // failing the page: a missing marker beats a missing plan.
        val farmScaleThreshold = world?.farmScaleThreshold ?: World.DEFAULT_FARM_SCALE_THRESHOLD
        val farmDismissals = farmDismissalsRead.await()

        // ?drill=<item> deep-links into a target's chain so reload/share lands on the drill,
        // not the plan. Resolves only when the plan derives and the item is an actual target;
        // otherwise falls through to the normal lens render.
        val drillItemId = request.queryParameters["drill"]
            ?.let { URLDecoder.decode(it, StandardCharsets.UTF_8) }
            ?.takeIf { it.isNotBlank() }

        // What needs the plan.
        // Designs in the bank that answer this plan's demand (MCO-294). Scoped to the viewer,
        // because the bank is public ideas plus their own — a shared computation would show one
        // user another's private designs.
        val farmSuggestionsRead = async {
            val coveredByPlannedFarms = pendingFarmSuppliesFor(worldId, projectId, plan)
            farmSuggestionsFor(
                plan, farmScaleThreshold, user.id, projectId, worldId, coveredByPlannedFarms,
                project.importedFromIdea?.id, farmDismissals.itemIds(),
                knownWorldVersion = world?.version,
            )
        }
        // Two different questions, deliberately two sources (MCO-461):
        //  - what the world already covers, for suppressing a suggestion (#417) — no threshold,
        //    because a farm that covers an item makes a second design for it pointless at any size
        //  - what this project *waits on*, for the prerequisite line — thresholded and
        //    cycle-ordered, because that is an ordering claim and shares the roadmap's rules
        // The second reads the roadmap's edges, which are built from the demand the derivation has
        // just stored, so it waits for the plan: read alongside it, a project's first visit would
        // show no prerequisites.
        val prerequisiteFarmsRead = async { prerequisiteFarmsFor(worldId, projectId) }
        // A tag id (the "Answered for you" links) lands on the member it was answered with (MCO-699),
        // which needs the overrides before the tree rather than after it.
        val drillOverridesRead = async {
            if (drillItemId != null && plan != null) GetPlanOverridesStep.process(projectId).getOrNull() ?: PlanOverrides.NONE else PlanOverrides.NONE
        }
        val versionGapsRead = async { versionGapsForPlan(projectId, plan) }
        // Which farm supplies each Collect line and how long it runs (MCO-604).
        val farmRunsRead = async { FarmRuns.forPlan(worldId, projectId, plan, progressMap) }
        // A running farm's page says what to set it to (MCO-605). Only a DONE farm supplies, so only
        // its page asks; failing to load it leaves the section out rather than failing the page.
        val farmAsksRead = async {
            if (project.state == ProjectState.DONE && productions.suppliedItems.isNotEmpty()) {
                FarmAsks.load(worldId, projectId, project.name).getOrNull()
            } else {
                null
            }
        }

        val drillOverrides = drillOverridesRead.await()
        val drillTarget: TargetTree? = drillItemId?.let { plan?.drillTreeFor(it, drillOverrides) }
        val drillFocusId = drillItemId?.let { plan?.drillFocusFor(it, drillOverrides) ?: it }
        val drillGraph = if (drillTarget != null) getGraphForWorld(worldId) else null
        val drillCandidateCounts = if (drillTarget != null) buildCandidateCounts(drillTarget, drillGraph) else emptyMap()
        val drillNodeIngredients = if (drillTarget != null && plan != null) buildNodeIngredients(plan) else emptyMap()

        respondHtml(
            projectDetailPage(
                user, project, world?.name ?: getWorldName(worldId), resources.getOrNull() ?: emptyList(), tasks,
                isWorldAdmin = isAdminRead.await(), plan = plan, progressMap = progressMap,
                measurements = measurementsRead.await(),
                productions = productions,
                pendingFarms = prerequisiteFarmsRead.await(),
                drillTarget = drillTarget, drillCandidateCounts = drillCandidateCounts,
                drillNodeIngredients = drillNodeIngredients, drillHighlightItemId = drillFocusId,
                drillOverrides = drillOverrides, drillGraph = drillGraph,
                farmScaleThreshold = farmScaleThreshold,
                farmSuggestions = farmSuggestionsRead.await(),
                versionGaps = versionGapsRead.await(),
                farmDismissals = farmDismissals,
                farmRuns = farmRunsRead.await(),
                farmAsks = farmAsksRead.await(),
                isRenewable = isRenewableRead.await(),
                stackSizes = stackSizesRead.await(),
            )
        )
    }
}
