package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.world.World
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.minecraft.isRenewableInVersion
import app.mcorg.pipeline.minecraft.isRenewableInWorld
import app.mcorg.pipeline.minecraft.stackSizesForVersion
import app.mcorg.pipeline.minecraft.stackSizesForWorld
import app.mcorg.pipeline.project.commonsteps.GetProjectByIdStep
import app.mcorg.pipeline.project.resources.GetProductionsViewStep
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.pipeline.resources.FarmDismissal
import app.mcorg.pipeline.resources.FarmRun
import app.mcorg.pipeline.resources.FarmRuns
import app.mcorg.pipeline.resources.FarmSuggestion
import app.mcorg.pipeline.resources.GetDemandStateStep
import app.mcorg.pipeline.resources.GetProjectMeasurementsStep
import app.mcorg.pipeline.resources.PendingFarmSupply
import app.mcorg.pipeline.resources.PreloadedPlanInputs
import app.mcorg.pipeline.resources.ProjectMeasurements
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.pipeline.resources.commonsteps.GetProgressForProjectStep
import app.mcorg.pipeline.resources.derivePlanForPage
import app.mcorg.pipeline.resources.farmDismissalsFor
import app.mcorg.pipeline.resources.farmSuggestionsFor
import app.mcorg.pipeline.resources.itemIds
import app.mcorg.pipeline.resources.pendingFarmSuppliesFor
import app.mcorg.pipeline.resources.prerequisiteFarmsFor
import app.mcorg.pipeline.task.commonsteps.GetActionTasksForProjectStep
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.pipeline.world.settings.general.versionGapsForPlan
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.templated.dsl.pages.ProductionsView
import app.mcorg.presentation.templated.dsl.pages.gatheringPlannerFragment
import app.mcorg.presentation.utils.getUser
import io.ktor.server.application.ApplicationCall
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Everything `#project-content` is drawn from: what the project page, `detail-content` and every
 * mutation that re-renders the planner region read (MCO-822).
 *
 * One loader for the three, so they read the same things the same way: the page used to read its
 * inputs in waves while the fragment and the re-render after a mutation read the same inputs one
 * after another, the `world` row five times among them.
 */
internal data class PlannerRegion(
    /** Null when the row could not be read; the readers below then fall back to reading the version themselves. */
    val world: ProjectPageWorld?,
    val project: Project,
    val resources: List<ResourceGatheringItem>,
    val tasks: List<ActionTask>,
    val plan: GatheringPlan?,
    val progressMap: Map<String, Int>,
    val measurements: ProjectMeasurements,
    val prerequisiteFarms: List<PendingFarmSupply>,
    val farmScaleThreshold: Int,
    val farmSuggestions: List<FarmSuggestion>,
    val versionGaps: Set<String>,
    val isWorldAdmin: Boolean,
    val farmDismissals: List<FarmDismissal>,
    val farmRuns: List<FarmRun>,
    val isRenewable: (String) -> Boolean,
    val stackSizes: StackSizes,
    val productions: ProductionsView,
    val farmAsks: FarmAsks?,
) {
    /** `#project-content` itself. */
    fun fragment(outOfBand: Boolean = false, arrange: Boolean = false): String = gatheringPlannerFragment(
        project, resources, tasks, plan, progressMap, measurements,
        prerequisiteFarms, farmScaleThreshold,
        farmSuggestions, versionGaps, isWorldAdmin, farmDismissals,
        farmRuns,
        isRenewable,
        stackSizes,
        outOfBand = outOfBand,
        arrange = arrange,
        productions = productions, farmAsks = farmAsks,
    )
}

/**
 * Reads a [PlannerRegion], or answers the call with the error and returns null.
 *
 * The reads go out in waves rather than one after another (MCO-814), because nearly all of them
 * depend on nothing but the two ids:
 *
 * 1. The demand state, alone, when the plan is derived here: the derivation stores its result only
 *    if that generation is unchanged since before its inputs were read (MCO-584), so nothing the
 *    derivation is handed may be read ahead of it.
 * 2. Everything keyed by the ids alone, together, including the one read of the `world` row.
 * 3. The derivation (handed the world row and the project's rows), the two lookups keyed by the
 *    version, and the farm's uses once the project's state is known.
 * 4. What needs the plan, or the demand it stores: suggestions, prerequisites, version gaps, runs.
 *
 * The waves hold several pooled connections at once for a shorter time. That shortens one request;
 * it does not let the pool serve more requests a second, which only fewer statements do.
 *
 * [knownWorld] is the `world` row when the caller has read it already, so the route reads it once.
 *
 * [derived] is a plan the caller already derived in this request (MCO-815), read with
 * [app.mcorg.pipeline.resources.forPage]; null derives it here. A failed read of the project, its
 * resources, its tasks or its plan is an error response, not an empty region: this answers every
 * change made on the plan, and an empty plan sent with a 200 reads as "your resources are gone".
 * Failures are reported in that order. Everything else decorates the plan and degrades to nothing.
 */
internal suspend fun ApplicationCall.loadPlannerRegion(
    worldId: Int,
    projectId: Int,
    derived: Result<AppFailure, GatheringPlan?>? = null,
    /** The `world` row, when the caller has already read it in this request: it is not read again. */
    knownWorld: ProjectPageWorld? = null,
): PlannerRegion? {
    val user = getUser()

    // 1.
    val demandState = if (derived == null) GetDemandStateStep(projectId).process(Unit).getOrNull() else null

    return coroutineScope {
        // 2.
        val projectRead = async { GetProjectByIdStep.process(projectId) }
        val worldRead = async { knownWorld ?: GetProjectPageWorldStep.process(worldId).getOrNull() }
        val resourcesRead = async { GetAllResourceGatheringItemsStep.process(projectId) }
        val productionsRead = async { GetProductionsViewStep.process(projectId) }
        val tasksRead = async { GetActionTasksForProjectStep.process(projectId) }
        val isAdminRead = async { ValidateWorldMemberRole<Unit>(user, Role.ADMIN, worldId).process(Unit) is Result.Success }
        // Load persisted progress for all items in the project (covers derived activities too)
        val progressRead = async { GetProgressForProjectStep.process(projectId).getOrNull() ?: emptyMap() }
        // What this world has decided against farming (MCO-407), shared by the suggestion match and
        // the roll-up so the two cannot contradict each other in one region.
        val farmDismissalsRead = async { farmDismissalsFor(worldId) }
        // What the tagged chests hold (MCO-539). Empty where nothing is tagged, which is what keeps
        // the Chests column blank rather than apologetic.
        val measurementsRead = async {
            GetProjectMeasurementsStep.process(projectId).getOrNull() ?: ProjectMeasurements.NONE
        }

        // 3. A world row that could not be read leaves the derivation to read it itself, so a
        // failure there fails or empties the plan exactly as it would on its own. Same for the
        // rows: a failed read must not reach the derivation as "no targets", which it would store.
        val world = worldRead.await()
        val resources = resourcesRead.await()
        val planRead = async {
            derived ?: derivePlanForPage(
                projectId, worldId,
                preloaded = world?.version?.let { version ->
                    resources.getOrNull()?.let { items -> PreloadedPlanInputs(demandState, version, world.woodSpecies, items) }
                },
            )
        }
        val isRenewableRead = async {
            if (world?.version != null) isRenewableInVersion(world.version) else isRenewableInWorld(worldId)
        }
        val stackSizesRead = async {
            if (world?.version != null) stackSizesForVersion(world.version) else stackSizesForWorld(worldId)
        }

        val project = when (val r = projectRead.await()) {
            is Result.Success -> r.value
            is Result.Failure -> {
                defaultHandleError(r.error)
                return@coroutineScope null
            }
        }
        // What the project says it makes, read for every state: a built page draws it, and an unbuilt
        // project with nothing else planned must not be called empty when it says what it makes
        // (MCO-739). The uses only for a built one. A failed read leaves the section out.
        val productionsWithUses = async {
            (productionsRead.await().getOrNull() ?: ProductionsView(emptyList())).withUsesIfBuilt(project)
        }
        val resourceRows = when (resources) {
            is Result.Success -> resources.value
            is Result.Failure -> {
                defaultHandleError(resources.error)
                return@coroutineScope null
            }
        }
        val tasks = when (val r = tasksRead.await()) {
            is Result.Success -> r.value
            is Result.Failure -> {
                defaultHandleError(r.error)
                return@coroutineScope null
            }
        }
        val plan = when (val r = planRead.await()) {
            is Result.Success -> r.value
            is Result.Failure -> {
                defaultHandleError(r.error)
                return@coroutineScope null
            }
        }
        val progressMap = progressRead.await()
        // The world's "worth a farm" line (MCO-401). Falls back to the default rather than failing
        // the region: a missing marker beats a missing plan.
        val farmScaleThreshold = world?.farmScaleThreshold ?: World.DEFAULT_FARM_SCALE_THRESHOLD
        val farmDismissals = farmDismissalsRead.await()

        // 4.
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
        val versionGapsRead = async { versionGapsForPlan(projectId, plan) }
        // Which farm supplies each Collect line and how long it runs (MCO-604).
        val farmRunsRead = async { FarmRuns.forPlan(worldId, projectId, plan, progressMap) }
        // A running farm's page says what to set it to (MCO-605). Only a DONE farm supplies, so only
        // its page asks; failing to load it leaves the section out rather than failing the region.
        val productions = productionsWithUses.await()
        val farmAsksRead = async {
            if (project.state == ProjectState.DONE && productions.suppliedItems.isNotEmpty()) {
                FarmAsks.load(worldId, projectId, project.name).getOrNull()
            } else {
                null
            }
        }

        PlannerRegion(
            world = world,
            project = project,
            resources = resourceRows,
            tasks = tasks,
            plan = plan,
            progressMap = progressMap,
            measurements = measurementsRead.await(),
            prerequisiteFarms = prerequisiteFarmsRead.await(),
            farmScaleThreshold = farmScaleThreshold,
            farmSuggestions = farmSuggestionsRead.await(),
            versionGaps = versionGapsRead.await(),
            isWorldAdmin = isAdminRead.await(),
            farmDismissals = farmDismissals,
            farmRuns = farmRunsRead.await(),
            isRenewable = isRenewableRead.await(),
            stackSizes = stackSizesRead.await(),
            productions = productions,
            farmAsks = farmAsksRead.await(),
        )
    }
}
