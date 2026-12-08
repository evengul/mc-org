package app.mcorg.pipeline.resources

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * Stores a derivation's demand after the response has gone, for the requests whose response does
 * not read it (MCO-816).
 *
 * The plan progress counter is the most-pressed button in the app, and every press of a target's
 * counter changes the plan, so the write-through ([GenerateGatheringPlanStep.store]: an upsert, a
 * delete and a batch insert in one transaction) ran on every press, about a quarter of the press's
 * time. A press on any other line changes nothing the derivation reads, keeps its fingerprint
 * (V2_111_0), and so writes nothing at all. Nothing in the press's response reads `project_demand`; only other
 * pages do, later.
 *
 * ## Why storing late is still correct
 *
 * The write is MCO-584's compare-and-set, unchanged. The generation was read on the request, before
 * any input, and the save lands only while it still holds. A later press bumps the generation in the
 * same transaction as its count, so an earlier press's write that arrives after it writes nothing,
 * and the later press's own write is the one that lands. Until something lands, the project's
 * fingerprint is the one the trigger nulled, which every reader already treats as "not derived":
 *
 * - the roadmap re-derives the project itself ([GetWorldDemandCoverageStep]), so it is never stale;
 * - the project page derives and stores synchronously before it reads its own demand;
 * - the pages that read *other* projects' demand without filling it in (`FarmAsks`, the mod's
 *   storage view) see the previous derivation for the few milliseconds the write takes — the same
 *   staleness `DemandInvalidation.kt` already accepts for them, for far longer.
 *
 * A write lost to a restart or a failed save leaves the same state, and the same recovery.
 *
 * ## Not charged to the request
 *
 * The scope is the application's, not the call's, so the request's [app.mcorg.pipeline.RequestCost]
 * is not in its context and the statements are not counted against the press — as for the event
 * bus. They do still hold a pool connection for their length.
 */
internal object DemandWriteBehind {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + CoroutineName("seam-demand-write-behind"))

    /** Tests swap in a dispatcher they control, to hold a write back and release it. */
    @Volatile
    internal var dispatcher: CoroutineDispatcher = Dispatchers.IO

    fun store(write: DemandWrite) {
        scope.launch(dispatcher) { GenerateGatheringPlanStep.store(write) }
    }

    /** Waits for every write started so far. Tests only. */
    internal suspend fun awaitIdle() {
        job.children.toList().joinAll()
    }
}
