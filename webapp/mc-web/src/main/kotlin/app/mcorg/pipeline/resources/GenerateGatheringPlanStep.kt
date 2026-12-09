package app.mcorg.pipeline.resources

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.resources.ResourceSourceType
import app.mcorg.pipeline.Step
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.GatheringPlanner
import app.mcorg.engine.plan.PlanContext
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.PlanTarget
import app.mcorg.engine.plan.SupplySource
import app.mcorg.engine.plan.UnitCostModel
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.chargeEngine
import app.mcorg.pipeline.currentRequestCost
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.minecraft.GetItemSourceGraphForVersionStep
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.config.CachedItemSourceGraph
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * Input bundle for [GenerateGatheringPlanStep].
 *
 * @param projectId the project whose resource_gathering rows are the planning targets
 *   and whose persisted [PlanOverrides] (source pins and tag-member choices) are loaded.
 * @param worldId the world that owns the project — used to resolve its Minecraft version,
 *   which drives the cached [ItemSourceGraph].
 * @param assumeBuilt projects to plan *as if* they were producing (MCO-572), on top of the world's
 *   DONE farms. Empty — every existing caller — means exactly what it always meant. A non-empty set
 *   is a hypothetical plan: it is returned but never written to `project_demand`, which must only
 *   ever hold the world as it is. The roadmap caches those separately ([ScenarioDemand]).
 */
data class GatheringPlanInput(
    val projectId: Int,
    val worldId: Int,
    val assumeBuilt: Set<Int> = emptySet(),
    val preloaded: PreloadedPlanInputs? = null,
)

/**
 * Inputs a caller has already read, so the derivation does not read them again (MCO-814): the
 * project page needs the world row and the project's rows for itself.
 *
 * **[demandState] must have been read before everything else in here.** The derivation stores its
 * plan only if the generation is unchanged since before its inputs were read (MCO-584); an input
 * read ahead of the generation would let an invalidation in between go unseen, and a plan of the
 * old inputs would be stored as current. A null [demandState] (its read failed) loses the
 * write-through, as it does when the derivation reads it itself.
 *
 * Only real plans take this: a hypothetical one ([GatheringPlanInput.assumeBuilt]) never stores.
 */
data class PreloadedPlanInputs(
    val demandState: DemandState?,
    /** The world's version; the derivation's own read fails [AppFailure.DatabaseError.NotFound] when there is none. */
    val worldVersion: String,
    val woodSpecies: String?,
    val items: List<ResourceGatheringItem>,
)

/**
 * The plan for rendering the project page or its plan region. No targets
 * ([AppFailure.ValidationError]) and no ingested graph for the world's version
 * ([AppFailure.DatabaseError.NotFound]) are "no plan", which the page shows as its empty state;
 * anything else is a failure to report, not an empty plan to show.
 *
 * [preloaded] is what the caller has already read (MCO-814), under the rule on [PreloadedPlanInputs].
 */
internal suspend fun derivePlanForPage(
    projectId: Int,
    worldId: Int,
    preloaded: PreloadedPlanInputs? = null,
): Result<AppFailure, GatheringPlan?> =
    forPage(GenerateGatheringPlanStep.process(GatheringPlanInput(projectId, worldId, preloaded = preloaded)))

/** [derivePlanForPage]'s reading of a derivation's result: the empty states are "no plan". */
internal fun forPage(derived: Result<AppFailure, GatheringPlan>): Result<AppFailure, GatheringPlan?> =
    when (derived) {
        is Result.Success -> Result.success(derived.value)
        is Result.Failure -> when (derived.error) {
            is AppFailure.ValidationError, is AppFailure.DatabaseError.NotFound -> Result.success(null)
            else -> Result.failure(derived.error)
        }
    }

/**
 * Derives a [GatheringPlan] for a project's resource gathering without persisting it.
 *
 * Execution order:
 * 1. Load the world's Minecraft version string.
 * 2. Obtain the cached [ItemSourceGraph] for that version.
 * 3. Load all resource_gathering rows for the project.
 * 4. Exclude rows marked `ignored` (MCO-247) — kept in storage for reversibility, but
 *    excluded from the derivation input so shared intermediates recompute without them.
 * 5. Build [PlanTarget]s: amount = max(0, required − collected); skip fully-collected rows.
 * 6. Build the [SupplySource] map (MCO-296): operational (DONE) projects' productions
 *    supply the whole world as [SupplySource.Farm] terminals — targets and engine-derived
 *    intermediates alike. Explicit row-level choices win over ambient farm supply: a
 *    `manual` source pick opts that item out, and a project link overlays it as a
 *    [SupplySource.LinkedProject] terminal.
 * 7. Load persisted [PlanOverrides] for the project.
 * 8. Run [GatheringPlanner.plan].
 * 9. Materialise the demand it implies for `project_demand`, from that plan as it is.
 * 10. Return it with each target's logged part added back ([LoggedAgainstTargets]), since every
 *    line subtracts what is logged itself. [processDemand] returns it as it is.
 *
 * Fails with:
 * - [AppFailure.DatabaseError.NotFound] when the world or its version graph is not found.
 * - [AppFailure.DatabaseError.DatabaseError] on any query failure.
 * - [AppFailure.ValidationError] when there are no positive-amount targets (all items
 *   are already fully collected).
 */
/**
 * A question worth less than this share of the plan's minutes is answered rather than asked
 * (MCO-410). **0.01%**, and the number is measured rather than felt.
 *
 * Measured on the only two real projects that exist, world 3:
 *
 * ```
 *   shulker_boxes             9.65%   <- ask
 *   planks                    6.60%   <- ask
 *   smelts_to_glass           1.81%   <- ask
 *   wooden_slabs              0.16%   <- ask
 *   stone_crafting_materials  0.047%  <- ASK, and this is the constraint
 *   coals                     0.0014% <- assume
 *   logs                      0.0011% <- assume
 *   soul_fire_base_blocks     0.0002% <- assume
 * ```
 *
 * `stone_crafting_materials` is what pins it. By share it is trivial — a twentieth of a percent —
 * but it is among the questions real users have actually answered, so a plausible-looking 1%
 * threshold would have decided it for them. This leaves fifty times the margin.
 *
 * Two honest caveats on that reasoning, both worth knowing before anyone raises the number:
 *
 * - The override rows behind "users answered this" were read from MCO-410's write-up, not from
 *   the database in front of you. Live overrides move; check before leaning on them again.
 * - In world 3 the question is answered anyway, because cobblestone is farm-supplied and a tag
 *   with a supplied member costs *nothing*, which is below every threshold rather than below this
 *   one. That is deliberate and safe for a reason unrelated to this number — see [TagAssumptions]:
 *   an open tag is always a recipe ingredient, so no assumption can change what the build ends up
 *   containing, only which pile is gathered on the way.
 *
 * What is left below the line is exactly the tail MCO-410 named when it was filed —
 * `soul_fire_base_blocks` and `coals` — which is the strongest evidence available that the metric
 * and the number agree with the intent.
 *
 * It is a share rather than a count on purpose: three coal is nothing here and everything in a
 * starter base, and only a share means the same thing in both.
 */
private const val ASSUME_TAG_BELOW_SHARE = 0.0001

/**
 * A derived plan, and what its write-through would store, between [GenerateGatheringPlanStep.derive] and its store.
 * [pickWithoutPin] is the planner's own source for the item named by `derive`'s `leaveOutPin`, or null when none was named.
 */
internal data class Derivation(
    /** The plan as its lines read it: each target's logged part added back ([LoggedAgainstTargets]). */
    val plan: GatheringPlan?,
    val write: DemandWrite?,
    val pickWithoutPin: String? = null,
    /** The tag answers `derive`'s `answer` chose and the [plan] already carries; empty when none was asked for. */
    val answers: Map<String, String> = emptyMap(),
    /** The planner's own plan, targets net of what is logged: what is left to gather, as [write] stores it. */
    val demand: GatheringPlan? = plan,
)

/**
 * Chooses tag answers from a derived plan: tag id → member id, in the order they should be written.
 * Given the plan before any of them, and the graph and cost model it was ranked with.
 */
typealias TagAnswerer = (plan: GatheringPlan, graph: ItemSourceGraph, costModel: UnitCostModel) -> Map<String, String>

/**
 * The plan with tag answers applied that are not stored yet (MCO-823), from
 * [GenerateGatheringPlanStep.deriveAnswering]. [plan] fails as [GenerateGatheringPlanStep.process] does.
 *
 * Nothing is stored. The caller writes [answers], then stores [write] under the generation its own
 * writes left behind, and only if nothing else invalidated the project first
 * ([GenerateGatheringPlanStep.storeAfterAnswers]).
 */
data class AnsweredDerivation internal constructor(
    val answers: Map<String, String>,
    val plan: Result<AppFailure, GatheringPlan>,
    internal val write: DemandWrite?,
) {
    /** The generation the derivation read before its inputs, or null when it will not be stored. */
    val readGeneration: Long? get() = write?.generation
}

/**
 * The plan after a pin, and what the planner picks for the pinned item when the pin is left out:
 * MCO-506's `planner_pick`, from the same reads as the plan (MCO-815). [plan] fails as
 * [GenerateGatheringPlanStep.process] does.
 */
data class PinnedDerivation(val plan: Result<AppFailure, GatheringPlan>, val plannerPick: String?)

/** What a real (not hypothetical) derivation writes back; [generation] is what it read before its inputs. */
internal data class DemandWrite(
    val projectId: Int,
    val generation: Long,
    /** The fingerprint stored when [generation] was read; [GenerateGatheringPlanStep.store] skips an identical write. */
    val storedFingerprint: DemandFingerprint?,
    val fingerprint: DemandFingerprint,
    val gameDataEpoch: Instant?,
    val plan: GatheringPlan?,
)

object GenerateGatheringPlanStep : Step<GatheringPlanInput, AppFailure, GatheringPlan> {

    private val worldVersionQuery = DatabaseSteps.query<Int, String?>(
        sql = SafeSQL.select("SELECT version FROM world WHERE id = ?"),
        parameterSetter = { ps, worldId -> ps.setInt(1, worldId) },
        resultMapper = { rs -> if (rs.next()) rs.getString("version") else null }
    )

    override suspend fun process(input: GatheringPlanInput): Result<AppFailure, GatheringPlan> {
        val derivation = when (val r = derive(input)) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        derivation.write?.let { store(it) }
        return planOf(derivation)
    }

    /**
     * [process], but the planner's own plan: targets net of what is logged, so every quantity is
     * what is left to gather and nothing reads progress beside it. What `project_demand` stores;
     * for a reader that pairs quantities with progress, [process].
     */
    suspend fun processDemand(input: GatheringPlanInput): Result<AppFailure, GatheringPlan> {
        val derivation = when (val r = derive(input)) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        derivation.write?.let { store(it) }
        return planOf(derivation.copy(plan = derivation.demand))
    }

    /**
     * [process] for a project whose live overrides already hold a source pin on [pinnedItemId], and
     * what the planner picks for that item without it (MCO-815). One derivation, so one set of
     * reads; the engine runs twice, once with the overrides minus the pin. The pin route writes
     * first and derives after, so the plan it renders is read from what is stored.
     *
     * The pick is the planner's own answer with no pin on the item at all, not the source a pin
     * being replaced had chosen: a re-pin records what the planner says, not what the user said
     * last time.
     */
    suspend fun processLeavingOutPin(input: GatheringPlanInput, pinnedItemId: String): PinnedDerivation {
        val derivation = when (val r = derive(input, leaveOutPin = pinnedItemId)) {
            is Result.Success -> r.value
            is Result.Failure -> return PinnedDerivation(r, plannerPick = null)
        }
        derivation.write?.let { store(it) }
        return PinnedDerivation(planOf(derivation), derivation.pickWithoutPin)
    }

    /**
     * The plan with the answers [answer] picks from it already applied, and those answers (MCO-823).
     * One derivation, so one set of reads; the engine runs twice, the second time with the answers
     * added to the live overrides in memory. Used where the answers can only be known from a plan
     * and are inputs to the plan that is drawn after them: the bulk answer of the folded questions.
     *
     * Not stored: the answers are not written yet, so this plan is not of the stored inputs. See
     * [AnsweredDerivation]. With no answers it is an ordinary derivation, and is stored here.
     */
    suspend fun deriveAnswering(input: GatheringPlanInput, answer: TagAnswerer): Result<AppFailure, AnsweredDerivation> {
        val derivation = when (val r = derive(input, answer = answer)) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        if (derivation.answers.isEmpty()) {
            derivation.write?.let { store(it) }
            return Result.success(AnsweredDerivation(emptyMap(), planOf(derivation), write = null))
        }
        return Result.success(AnsweredDerivation(derivation.answers, planOf(derivation), derivation.write))
    }

    /**
     * Stores an [AnsweredDerivation] once its answers are written, under [generation]: what the
     * project's demand generation became through the answers' own writes. The caller vouches that
     * nothing else invalidated the project between the derivation's read and those writes
     * (`writeAnswers`); the compare-and-set still refuses anything after.
     *
     * The stored fingerprint the derivation read is dropped: the answers' writes nulled it, so an
     * answered plan that hashes to the old one is still a write, not a skip.
     */
    internal suspend fun storeAfterAnswers(derivation: AnsweredDerivation, generation: Long) {
        derivation.write?.let { store(it.copy(generation = generation, storedFingerprint = null)) }
    }

    private fun planOf(derivation: Derivation): Result<AppFailure, GatheringPlan> =
        derivation.plan?.let { Result.success(it) } ?: Result.failure(
            AppFailure.customValidationError("targets", "Everything is collected, so there is nothing left to plan")
        )

    /**
     * The read half: everything up to the plan, and what [store] would write for it. Split from
     * [process] so a test can land an invalidation between the two (MCO-584), and so the progress
     * press can store after its response ([DemandWriteBehind], MCO-816). A null plan is "nothing
     * left to plan".
     */
    internal suspend fun derive(
        input: GatheringPlanInput,
        leaveOutPin: String? = null,
        answer: TagAnswerer? = null,
    ): Result<AppFailure, Derivation> {
        // 0. The generation of the project's stored demand, before any input is read: the write
        // lands only if no invalidation has happened since (SaveProjectDemandStep). Hypothetical
        // plans are never written, so never need it. A failed read only loses the write-through,
        // as a failed write does.
        currentRequestCost()?.recordDerivation()
        val preloaded = input.preloaded?.takeIf { input.assumeBuilt.isEmpty() }
        val demandState = when {
            input.assumeBuilt.isNotEmpty() -> null
            preloaded != null -> preloaded.demandState
            else -> GetDemandStateStep(input.projectId).process(Unit).getOrNull()
        }

        // 1. Resolve world version
        val versionString = preloaded?.worldVersion ?: when (val r = worldVersionQuery.process(input.worldId)) {
            is Result.Success -> r.value ?: return Result.failure(AppFailure.DatabaseError.NotFound)
            is Result.Failure -> return r
        }

        // Steps 1b-3 and 6-8's reads depend on nothing but the ids and the version, so they go out
        // together (MCO-814). All of them come after the generation read above, which is the only
        // ordering MCO-584 needs. A failure in any one fails the derivation, as it did in series.
        val reads = coroutineScope {
            // 1b. When that version's game data last finished ingesting, stored with the plan. Read
            // from the ledger rather than the TTL cache, which also refreshes the cache so step 2
            // rebuilds a graph that predates it: a cached epoch would let a plan built on the old
            // graph be stored as a plan of the new data. Read before the graph, so a re-ingest landing
            // between the two makes this plan look older than its data (one redundant re-derive),
            // never newer.
            // 2. Get (or build and cache) the item-source graph for that version. Taken as the cached
            // entry rather than the bare graph because the cost model is keyed by its build instant.
            // Charged to `derive` (MCO-635): a cache miss builds the graph here, which is engine work.
            val graphRead = async {
                val epoch = GetItemSourceGraphForVersionStep.freshEpoch(versionString)
                epoch to chargeEngine { GetItemSourceGraphForVersionStep.cached(versionString) }
            }
            // 3. Load all resource_gathering rows for this project. Awaited before the reads below:
            // with nothing left to plan, which is every finished farm, only the planner needs them,
            // and they are not sent.
            val itemsResult = preloaded?.items?.let { Result.success(it) }
                ?: GetAllResourceGatheringItemsStep.process(input.projectId)
            val nothingToPlan = itemsResult.getOrNull()
                ?.none { !it.ignored && it.required > it.collected }
                ?: true
            // 6. The world's running farms, and the assumed ones, for the supplied map.
            val runningRead = async {
                if (nothingToPlan) return@async Result.success(emptyList())
                GetWorldFarmSuppliesStep.process(
                    WorldFarmSuppliesInput(worldId = input.worldId, excludeProjectId = input.projectId)
                )
            }
            val assumedRead = async {
                if (nothingToPlan || input.assumeBuilt.isEmpty()) {
                    Result.success(emptyList())
                } else {
                    GetAssumedFarmSuppliesStep.process(
                        AssumedFarmSuppliesInput(projectIds = input.assumeBuilt, excludeProjectId = input.projectId)
                    )
                }
            }
            // 7. Load persisted overrides for this project
            val overridesRead = async {
                if (nothingToPlan) Result.success(PlanOverrides.NONE) else GetPlanOverridesStep.process(input.projectId)
            }
            // 8's input: which tree this world farms.
            val woodRead = async {
                when {
                    preloaded != null -> Result.success(preloaded.woodSpecies)
                    nothingToPlan -> Result.success(null)
                    else -> GetPreferredWoodSpeciesStep.process(input.worldId)
                }
            }
            DerivationReads(
                graphRead.await(), itemsResult, runningRead.await(), assumedRead.await(),
                overridesRead.await(), woodRead.await(),
            )
        }
        val (gameDataEpoch, graphResult) = reads.graph

        val cachedGraph = when (graphResult) {
            is Result.Success -> graphResult.value
            is Result.Failure -> return graphResult
        }
        val graph: ItemSourceGraph = cachedGraph.graph

        val items: List<ResourceGatheringItem> = when (val r = reads.items) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }

        // 4. Exclude ignored rows (MCO-247) before deriving targets/supply — an ignored
        // row stays in resource_gathering (reversible) but must not feed the plan, so its
        // share of any shared intermediates recomputes as if it were never a target.
        val activeItems = items.filterNot { it.ignored }

        // 5. Build targets — net of collected; skip fully-collected items. Net, so what is derived
        // from a half-logged target is for what is left of it; the plan the lines read adds the
        // logged part back (step 10, LoggedAgainstTargets).
        val targets: List<PlanTarget> = activeItems.mapNotNull { item ->
            val net = (item.required - item.collected).toLong()
            if (net <= 0) null
            else PlanTarget(Item(item.itemId, item.name), net)
        }

        if (targets.isEmpty()) {
            // Nothing left to plan is a derivation too: the project's stored rows are cleared and
            // it is marked derived, or the roadmap would keep drawing the demand it had before the
            // last item was collected (or the last target ignored).
            val write = demandState?.let {
                demandWrite(
                    input.projectId, it, versionString, gameDataEpoch, activeItems,
                    supplied = emptyMap(), overrides = PlanOverrides.NONE, plan = null, woodSpecies = null,
                )
            }
            return Result.success(Derivation(plan = null, write = write))
        }

        // 6. Build supplied map. The rule lives in ProjectSupply so the drill's picker can reach
        // the same answer (MCO-523) — folded from the rows already loaded here rather than
        // re-queried.
        val running = when (val r = reads.running) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        // Marked assumed, so an item both make keeps the running farm's label (ProjectSupply.producers).
        val assumed = when (val r = reads.assumed) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        val farms = running + assumed
        val supplied: Map<String, SupplySource> = ProjectSupply.fold(activeItems, farms)

        // 7. Persisted overrides for this project
        val overrides: PlanOverrides = when (val r = reads.overrides) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }

        // 8. Run the engine, told which tree this world farms (MCO-409). That one answer settles
        // `#planks`, `#wooden_slabs` and `#logs` — three askings of one question — instead of
        // three separate variant prompts. It defaults recipe *ingredients* only: targets are
        // concrete items, so a build that asked for oak planks still gets oak planks.
        val woodSpecies = when (val r = reads.woodSpecies) {
            is Result.Success -> r.value
            is Result.Failure -> return r
        }
        // The cost model is shared with the drill's source picker through PlanCostModel, so the
        // picker's "best" is the same call the plan ranked with (MCO-521). Building one is a
        // whole-graph relaxation (~100 ms) and plans are re-derived on every read, so it is cached
        // per (graph, supplied) rather than constructed here.
        val context = PlanContext(woodSpecies = woodSpecies, assumeTagBelowShare = ASSUME_TAG_BELOW_SHARE)
        val costModel = PlanCostModel.of(versionString, cachedGraph.builtAt, graph, supplied)
        val firstPlan = chargeEngine {
            GatheringPlanner.plan(graph, targets, supplied, overrides, context, costModel = costModel)
        }

        // 8a. Answers chosen from that plan, applied in memory (deriveAnswering, MCO-823): the plan
        // with them is the plan once they are written. Engine work only, as 8b is.
        val answers = answer?.let { chargeEngine { it(firstPlan, graph, costModel) } }.orEmpty()
        val answeredOverrides = if (answers.isEmpty()) overrides
            else overrides.copy(tagMember = overrides.tagMember + answers)
        val plan = if (answers.isEmpty()) firstPlan else chargeEngine {
            GatheringPlanner.plan(graph, targets, supplied, answeredOverrides, context, costModel = costModel)
        }

        // 8b. The same inputs with one source pin left out (processLeavingOutPin): what the planner
        // itself picks for that item. Engine work only — every read above is shared.
        val pickWithoutPin = leaveOutPin?.let { item ->
            val withoutPin = overrides.copy(sourceByItem = overrides.sourceByItem - item)
            chargeEngine {
                GatheringPlanner.plan(graph, targets, supplied, withoutPin, context, costModel = costModel)
            }.nodes[item]?.source?.getKey()
        }

        // 9. Materialise the demand this plan implies (MCO-316), so the roadmap can match farms
        // against what the build actually consumes without deriving a plan per project. Written
        // here because this is the one place a plan already exists; skipped when nothing that
        // feeds the derivation has changed since the last write.
        // A hypothetical plan never lands here: `project_demand` is the world as it is, and every
        // reader of it — the roadmap's edges first of all — would believe the farms were built.
        val write = demandState?.let {
            demandWrite(input.projectId, it, versionString, gameDataEpoch, activeItems, supplied, answeredOverrides, plan, woodSpecies)
        }

        // 10. The lines subtract what is logged themselves, so they read each target in full.
        return Result.success(
            Derivation(
                plan = LoggedAgainstTargets.addedBack(plan, LoggedAgainstTargets.of(activeItems)),
                write = write,
                pickWithoutPin = pickWithoutPin,
                answers = answers,
                demand = plan,
            )
        )
    }

    private fun demandWrite(
        projectId: Int,
        state: DemandState,
        worldVersion: String,
        gameDataEpoch: Instant?,
        activeItems: List<ResourceGatheringItem>,
        supplied: Map<String, SupplySource>,
        overrides: PlanOverrides,
        plan: GatheringPlan?,
        woodSpecies: String?,
    ) = DemandWrite(
        projectId = projectId,
        generation = state.generation,
        storedFingerprint = state.fingerprint,
        fingerprint = DemandFingerprint.of(
            worldVersion = worldVersion,
            targets = activeItems.map {
                Triple(it.itemId, (it.required - it.collected).toLong(), it.sourceType?.name)
            },
            supplied = supplied.mapValues { (_, source) -> source.toString() },
            overrides = overrides.sourceByItem.map { "src:${it.key}" to it.value } +
                overrides.tagMember.map { "tag:${it.key}" to it.value },
            woodSpecies = woodSpecies,
            gameDataEpoch = gameDataEpoch,
        ),
        gameDataEpoch = gameDataEpoch,
        plan = plan,
    )

    /**
     * The write half: write-through of the derived demand. Deliberately best-effort.
     *
     * [project_demand] is a cache of something recomputable, and this runs on a read path — a
     * page that renders a plan should not fail because a cache write did. A failure leaves the
     * previous rows in place with their old fingerprint, so the next derivation retries. So does
     * an invalidation that landed after [derive] started reading: [SaveProjectDemandStep] then
     * writes nothing, and the project stays uncovered until it is derived from the new inputs.
     */
    internal suspend fun store(write: DemandWrite) {
        if (write.storedFingerprint == write.fingerprint) return

        val saved = SaveProjectDemandStep(write.projectId, write.fingerprint, write.generation, write.gameDataEpoch)
            .process(write.plan)
        when (saved) {
            // No exception and no row data in the message: a PostgreSQL error appends
            // `DETAIL: Key (col)=(value)`, which is user content. See documentation/logging.md.
            is Result.Failure -> logger.warn("Could not store derived demand for project {}", write.projectId)
            is Result.Success -> if (!saved.value) {
                logger.debug("Demand: project {} was invalidated mid-derivation; not stored", write.projectId)
            }
        }
    }

    private val logger = LoggerFactory.getLogger(GenerateGatheringPlanStep::class.java)
}

/** What [GenerateGatheringPlanStep.derive] reads once it knows the version, read together. */
private data class DerivationReads(
    val graph: Pair<Instant?, Result<AppFailure, CachedItemSourceGraph>>,
    val items: Result<AppFailure, List<ResourceGatheringItem>>,
    val running: Result<AppFailure, List<FarmSupplyRow>>,
    val assumed: Result<AppFailure, List<FarmSupplyRow>>,
    val overrides: Result<AppFailure, PlanOverrides>,
    val woodSpecies: Result<AppFailure, String?>,
)
