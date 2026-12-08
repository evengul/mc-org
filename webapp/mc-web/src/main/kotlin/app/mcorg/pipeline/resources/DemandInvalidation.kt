package app.mcorg.pipeline.resources

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.minecraft.GetItemSourceGraphForVersionStep
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * Invalidation of materialised demand when a world's **supply** changes (MCO-404), and the map of
 * every other input and what keeps it current (MCO-578, at the end).
 *
 * [DemandFingerprint] hashes every input a derivation reads, including the world's farm supply —
 * but it is only ever *checked* where demand is written (`GenerateGatheringPlanStep`, on the
 * project page). The roadmap reads the stored rows and derives only for projects that have none
 * at all ([GetWorldDemandCoverageStep]), so a project with **stale** rows served them forever.
 *
 * That gap is not hypothetical, because supply is world-scoped: marking one farm DONE changes
 * what every other project in the world has to gather. Their roadmap numbers stayed pre-farm
 * until somebody happened to open each project page.
 *
 * ## Why invalidate rather than revalidate on read
 *
 * Of the three approaches on MCO-404, this is the first: drop the fingerprint at the moment
 * supply changes and let the roadmap's existing fill-on-read path re-derive. It wins on
 * measurement, not on taste — against the real ingested `Forever world` (29 projects, 2 with
 * gathering rows, one of them the 555-target YAMS storage system):
 *
 * | Path                                            | Measured        |
 * | ----------------------------------------------- | --------------- |
 * | Warm roadmap load (all fingerprints present)     | 0.15 – 0.21 s   |
 * | Cold roadmap load (2 projects to derive)         | 1.50 s          |
 * | One 555-target derivation, cold                  | 0.63 – 0.83 s   |
 *
 * Revalidating on read (option 3) means one derivation per project per roadmap load — 0.7 s each
 * on this data, so a world where 29 projects have plans would spend ~20 s rendering a table. The
 * measured cost of *this* approach is one state-row write on an action nobody takes often, and the
 * re-derivation is paid lazily, once, by the next roadmap load — which is the cost fill-on-read
 * already permits and which the numbers above price at 0.7 s per affected project.
 *
 * ## Targeted by the farm's reach, not by world
 *
 * Invalidating the whole world would be simpler and more expensive: every planned project would
 * re-derive because one farm changed. A plan can only change where a price under it does, and a
 * supplied item costs nothing, so the prices that move are those of every item whose acquisition
 * can pass through what the farm makes — [app.mcorg.engine.model.ItemSourceGraph.getItemsDependingOn], the same links
 * `UnitCostModel` prices along. `project_demand` holds every node of a project's plan, targets
 * included, so a plan that could change has a row in that set, and the invalidation is a join.
 *
 * It used to join on the farm's items alone (MCO-404). That misses the plan a farm makes switch
 * recipe: furnaces from 8 cobblestone or 9 blackstone, and a blackstone farm going DONE makes the
 * blackstone recipe free while the stored plan, which has no blackstone row, stays current
 * (MCO-593).
 *
 * Measured against the real ingested `Forever world` (1.21.4: 1,265 items, 22 producers, 3
 * planned projects, one the 554-target YAMS storage system):
 *
 * | What                                                  | Measured                  |
 * | ----------------------------------------------------- | ------------------------- |
 * | Reverse index, built once per cached graph            | 6 – 7 ms                  |
 * | One farm's reach                                      | 8 µs – 0.9 ms             |
 * | Reach size, per farm                                  | 2 – 301 items (0.2 – 24%) |
 * | Re-derivations over all 22 farms flipping: this rule  | 34                        |
 * | … joining on the farm's items alone (missed 6)        | 28                        |
 * | … invalidating the whole world                        | 66                        |
 *
 * Reach is uneven by item: gunpowder 0.4% of the version, cobblestone 5.8%, string 8.6%, oak log
 * 29% (it is in every wooden thing). A project with hundreds of targets, like YAMS, is in nearly
 * every farm's reach and re-derives on any of them, as it did under the item join; the saving is
 * on the small, specific projects that make up most of a world. On the graph's cache miss
 * [supplyReach] builds it first (~0.8 – 1 s, off the call thread and outside any transaction), and
 * when it cannot be read at all, every stored plan in the world is invalidated rather than too few.
 *
 * ## What is deliberately *not* invalidated here
 *
 * Only the supplied **item set** matters. `DemandFingerprint` also hashes the producer's display
 * name (via `SupplySource.Farm`'s label), so renaming a farm changes the fingerprint — but the
 * derived demand rows are identical, so serving them is not stale in any way a reader could
 * observe. Rates are not in the fingerprint at all: V1 supply is unbounded (MCO-287), so a rate
 * is information rather than a constraint on the plan.
 *
 * ## Every input, and what keeps it current (MCO-578)
 *
 * Supply was the first input wired up, not the only one. Each input [DemandFingerprint] or
 * [GatheringPlanInput] reads, and the mechanism that makes a change to it reach the roadmap:
 *
 * | Input                                        | Kept current by                                   |
 * | -------------------------------------------- | ------------------------------------------------- |
 * | World farm supply                            | [InvalidateDemandSuppliedByStep], above           |
 * | World version                                | `UpdateWorldVersionStep`, in the same statement    |
 * | Preferred wood species (two doors)           | `UpdatePreferredWoodSpeciesStep`, in the same statement |
 * | A project's targets, plan overrides and links | Trigger `invalidate_project_demand` (V2_73_0) |
 * | A target's collected count                   | Trigger `invalidate_project_demand_for_target_progress` (V2_111_0, MCO-816): an intermediate's count is no input |
 * | Re-ingested game data for the same version   | Ingestion epoch read, hashed, stored and compared ([GetWorldDemandCoverageStep]) |
 * | The planner, cost model, or this derivation  | [DemandFingerprint.REVISION], stored and compared |
 *
 * The project's own inputs were left alone by MCO-404 because the project page re-derives on the
 * spot. Sixteen files write them, though, and the mod's sync, Field Log edits, adopting
 * measurements and adding from a schematic never re-derive; neither does the FK's
 * `ON DELETE SET NULL` that unlinks a requirement when the project solving it is deleted. The
 * worry that invalidating on every progress tick would re-derive too often does not hold for an
 * invalidation that is only a state-row write: re-derivation is lazy, so it costs one derivation per
 * project that changed since the world's roadmap was last opened, however many ticks there were.
 * Hence a trigger rather than handler calls — the rule is about the tables, not the doors.
 *
 * ### What "invalidate" writes (MCO-584)
 *
 * Every path above does the same thing to `project_demand_state`: null the fingerprint and bump
 * the generation, inserting the row when there is none. It used to delete the row, and a
 * derivation already running — inputs read, ~0.7 s of planning left — then wrote it back with the
 * old inputs' fingerprint, and the roadmap served that plan as current. The generation is what
 * `SaveProjectDemandStep` compares against the one the derivation read before its inputs.
 *
 * The world-wide paths reach every project in the world, and the supply path every project that has
 * nothing current stored, rows or not: a project on its first derivation has no row to bump
 * otherwise, and its in-flight save would land unopposed.
 *
 * ### Accepted staleness
 *
 * - **A count written while its item is being made a target.** The progress trigger (V2_111_0)
 *   invalidates only for a target's count, and its check cannot see a `resource_gathering` row
 *   another transaction has inserted but not committed. A derivation that read its inputs between
 *   the two commits stores a plan missing that count until the project's next invalidation. It
 *   takes a press on an intermediate line racing someone adding that item as a target; the mod's
 *   sync cannot hit it, because it only writes counts for target rows it can see.
 * - **Renaming a farm or a linked project.** Both names are in the fingerprint (the supply label),
 *   so the project page re-derives, but the demand rows come out identical, so nothing here
 *   invalidates. A linked project's state does not matter at all: a link supplies its item
 *   whatever state the other project is in (`ProjectSupply.fold`).
 * - **World settings that are not plan inputs.** Name, description, members, and the farm-scale
 *   threshold, which only decides how the roadmap *draws* a cycle (MCO-460), not what a plan holds.
 * - **Readers that are not the roadmap.** The project page's pending-farm notice
 *   (`PendingFarmSupply`, through `GetFarmSupplyEdgesStep`) and `ReporterStore` (the mod's storage
 *   view, polled every ~10 s per player) read other projects' `project_demand` without filling it
 *   in. After an invalidation they see the previous derivation until the roadmap or that
 *   project's own page re-derives it; the rows are still there, because every invalidation
 *   touches only the state. Filling in on those reads would put ~0.7 s per stale project on a
 *   page render and on the mod's poll.
 */
private val logger = LoggerFactory.getLogger("app.mcorg.pipeline.resources.DemandInvalidation")

/**
 * Invalidates the stored demand of every project in [worldId] whose plan touches an item that
 * [producerProjectId] produces, or any item that can be made from one (MCO-593), so the next
 * roadmap load re-derives them.
 *
 * Projects with gathering rows and nothing current stored are invalidated too, whatever their
 * plan touches (MCO-584). They have no `project_demand` rows to match on, so the item join cannot
 * see them, yet one may be on its first derivation right now — in the roadmap's fill loop — with
 * the pre-change supply already read. They are uncovered either way, so this costs nothing; what
 * it buys is the generation bump that stops that derivation storing its result as current.
 *
 * The producer itself is excluded: a farm's own plan never sees its own output as supply
 * (`WorldFarmSuppliesInput.excludeProjectId`), so its demand cannot have changed.
 *
 * Invalidating nulls the fingerprint and bumps the generation in `project_demand_state`
 * ([SaveProjectDemandStep] says why); `project_demand` is never touched. The rows stay readable
 * until the re-derivation replaces them, so a roadmap load that races an invalidation shows the old
 * numbers rather than an empty graph — the same "one load behind" the fill-on-read path has
 * always had, and strictly better than a project blinking out of the table.
 *
 * Call it **after** the change when the change leaves what it reads in place (a state transition).
 * When the change removes it (deleting a production row, deleting the project), call it before
 * the change **in the same transaction**, via [transactionConnection]. Committed on its own first,
 * the bump would come before the change, and a derivation starting in between would read the new
 * generation with the old supply and store its plan as current (MCO-584).
 *
 * [reach] is [supplyReach] of the producer, read **before** any transaction is opened: it can
 * load and build the graph, on other pool connections, and a transaction waiting on that would
 * hold its own connection meanwhile.
 *
 * @return the number of projects invalidated.
 */
data class InvalidateDemandSuppliedByStep(
    val worldId: Int,
    val producerProjectId: Int,
    val reach: SupplyReach,
    val transactionConnection: TransactionConnection? = null,
) : Step<Unit, AppFailure.DatabaseError, Int> {

    // "Nothing current stored" is GetWorldDemandCoverageStep's test of a current row — a
    // fingerprint, this code's revision, and the version's latest ingestion epoch — so a project
    // the roadmap is about to re-derive after a deploy or a re-ingest is reached as well. Rows are
    // locked in project order, so two invalidations in one world cannot deadlock on each other.
    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, Int> =
        DatabaseSteps.query<Unit, Int>(
            sql = SafeSQL.with(
                """
                WITH invalidated AS (
                    INSERT INTO project_demand_state (project_id, fingerprint, derived_at, generation)
                    SELECT c.id, NULL, NULL, 1
                    FROM projects c
                    WHERE c.world_id = ?
                      AND c.id <> ?
                      AND (
                          EXISTS (SELECT 1 FROM project_demand d
                                  WHERE d.project_id = c.id AND (? OR d.item_id = ANY(?)))
                          OR (EXISTS (SELECT 1 FROM resource_gathering rg WHERE rg.project_id = c.id)
                              AND NOT EXISTS (
                                  SELECT 1 FROM project_demand_state s
                                  WHERE s.project_id = c.id
                                    AND s.fingerprint IS NOT NULL
                                    AND s.revision = ?
                                    AND NOT EXISTS (
                                        SELECT 1 FROM world w
                                        JOIN minecraft_version_ingestion i
                                          ON i.version = w.version AND i.status = 'completed'
                                        WHERE w.id = c.world_id
                                          AND (s.game_data_epoch IS NULL OR s.game_data_epoch < i.completed_at)
                                    )))
                      )
                    ORDER BY c.id
                    ON CONFLICT (project_id) DO UPDATE
                        SET fingerprint = NULL, generation = project_demand_state.generation + 1
                    RETURNING project_id
                )
                SELECT count(*) AS invalidated FROM invalidated
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                val items = (reach as? SupplyReach.Items)?.ids.orEmpty()
                statement.setInt(1, worldId)
                statement.setInt(2, producerProjectId)
                statement.setBoolean(3, reach is SupplyReach.World)
                statement.setArray(4, statement.connection.createArrayOf("text", items.toTypedArray()))
                statement.setInt(5, DemandFingerprint.REVISION)
            },
            resultMapper = { rs -> rs.next(); rs.getInt("invalidated") },
            transactionConnection = transactionConnection,
        ).process(Unit)
}

/** What a change to one producer's supply can reach in its world's stored plans. */
sealed interface SupplyReach {
    /** Every item whose price the producer's items can move: their upward closure, them included. */
    data class Items(val ids: Set<String>) : SupplyReach

    /** The graph could not be read, so the closure is unknown: every plan with stored rows. */
    data object World : SupplyReach
}

/**
 * The [SupplyReach] of [producerProjectId]: every item it produces in any mode (MCO-588), closed
 * upward over the world's graph ([app.mcorg.engine.model.ItemSourceGraph.getItemsDependingOn]).
 *
 * Call it outside any transaction. On a cold cache it builds the graph (~0.8 – 1 s of CPU), on
 * [PlannerDispatcher] rather than the caller's thread, because production has one CPU, which the
 * call threads share (MCO-602). The epoch is read fresh first, as `GenerateGatheringPlanStep` does, so the reach is
 * never taken from an older graph than the one a plan was just derived on.
 *
 * When the graph cannot be read the reach is [SupplyReach.World], never the producer's items
 * alone: narrowing would silently miss every plan the farm could switch, which is the bug this
 * exists to close (MCO-593), while widening costs one lazy re-derivation per planned project.
 */
suspend fun supplyReach(worldId: Int, producerProjectId: Int): Result<AppFailure.DatabaseError, SupplyReach> {
    val items = when (
        val read = DatabaseSteps.query<Int, Set<String>>(
            sql = SafeSQL.select("SELECT item_id FROM project_productions WHERE project_id = ?"),
            parameterSetter = { statement, id -> statement.setInt(1, id) },
            resultMapper = { rs -> buildSet { while (rs.next()) add(rs.getString("item_id")) } },
        ).process(producerProjectId)
    ) {
        is Result.Failure -> return read
        is Result.Success -> read.value
    }
    if (items.isEmpty()) return Result.success(SupplyReach.Items(emptySet()))

    val graph = when (val version = GetWorldVersionStep.process(worldId)) {
        is Result.Failure -> null
        is Result.Success -> {
            GetItemSourceGraphForVersionStep.freshEpoch(version.value)
            withContext(PlannerDispatcher) { GetItemSourceGraphForVersionStep.process(version.value) }.getOrNull()
        }
    }
    if (graph == null) {
        logger.warn(
            "Demand: no graph for world {}, so a supply change in project {} invalidates every stored plan",
            worldId, producerProjectId,
        )
        return Result.success(SupplyReach.World)
    }
    return Result.success(SupplyReach.Items(graph.getItemsDependingOn(items)))
}

/**
 * Fire-and-forget wrapper for the handlers.
 *
 * Invalidation runs after the mutation it follows has already committed, on a request whose
 * result is a rendered fragment. Failing that request because a cache invalidation failed would
 * turn a stale number into a visible error, so a failure is logged and swallowed — the same
 * posture as the write-through in `GenerateGatheringPlanStep`. The cost of the swallowed case is
 * one world's roadmap staying one derivation behind until the next supply change or project
 * visit.
 */
suspend fun invalidateDemandSuppliedBy(worldId: Int, producerProjectId: Int) {
    val result = supplyReach(worldId, producerProjectId).flatMap { reach ->
        InvalidateDemandSuppliedByStep(worldId, producerProjectId, reach).process(Unit)
    }
    when (result) {
        is Result.Success ->
            if (result.value > 0) {
                logger.debug(
                    "Demand: invalidated {} project(s) in world {} after a supply change in project {}",
                    result.value, worldId, producerProjectId,
                )
            }
        // No exception and no row data in the message: a PostgreSQL error appends
        // `DETAIL: Key (col)=(value)`, which is user content. See documentation/logging.md.
        is Result.Failure ->
            logger.warn(
                "Demand: could not invalidate stored demand in world {} after a supply change in project {}",
                worldId, producerProjectId,
            )
    }
}

/**
 * The state half of the rule, shared by the two doors that move a project's state — the Field Log
 * badge and the project page's inline editor.
 *
 * DONE is the producing condition (MCO-287): crossing it in either direction is what adds or
 * removes world supply. Every other transition leaves the supplied item set alone, so it costs
 * nothing here.
 */
suspend fun invalidateDemandOnStateChange(
    worldId: Int,
    projectId: Int,
    from: ProjectState,
    to: ProjectState,
) {
    if (from == ProjectState.DONE || to == ProjectState.DONE) {
        invalidateDemandSuppliedBy(worldId, projectId)
    }
}
