package app.mcorg.config

import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.plan.UnitCostModel
import app.mcorg.pipeline.auth.commonsteps.GlobalRoles
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Centralized cache manager for reducing database round-trips.
 *
 * Every cache is bounded by size and TTL. Only successful results are cached.
 * Write operations must call the appropriate invalidation method after committing.
 */
object CacheManager {
    private val logger = LoggerFactory.getLogger(CacheManager::class.java)

    // ── Tier 1: Plugin existence checks ──────────────────────────────────

    /**
     * A user's global roles, ban included (MCO-638): the authority for every role check, read on
     * every signed-in request. Key: userId. The TTL is how long a role revoked by hand in the
     * database can outlive its revocation on a machine that has it cached.
     */
    val globalRoles: Cache<Int, GlobalRoles> = Caffeine.newBuilder()
        .maximumSize(1_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** World existence. Key: worldId */
    val worldExists: Cache<Int, Boolean> = Caffeine.newBuilder()
        .maximumSize(500)
        .expireAfterWrite(10, TimeUnit.MINUTES)
        .build()

    /** Project existence. Key: "worldId:projectId" */
    val projectExists: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(10, TimeUnit.MINUTES)
        .build()

    /** Action task existence. Key: "projectId:taskId" */
    val taskExists: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(5_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** Resource gathering existence. Key: "projectId:rgId" */
    val resourceGatheringExists: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(5_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** World member role check. Key: "userId:worldId:maxRoleLevel" */
    val worldMemberRole: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** Idea existence. Key: ideaId */
    val ideaExists: Cache<Int, Boolean> = Caffeine.newBuilder()
        .maximumSize(1_000)
        .expireAfterWrite(10, TimeUnit.MINUTES)
        .build()

    /**
     * Idea comment existence. Key: (ideaId, commentId).
     *
     * Keyed on the pair, not on commentId alone (MCO-351). The plugin behind this cache now
     * verifies the comment belongs to the idea in the path, and a commentId-only key would have
     * handed that check straight back: one legitimate visit to `/designs/7/comments/12` would cache
     * "12 exists", and `/designs/99/comments/12` would then sail through on the cache hit.
     */
    val ideaCommentExists: Cache<Pair<Int, Int>, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(10, TimeUnit.MINUTES)
        .build()

    /** Invite existence. Key: inviteId */
    val inviteExists: Cache<Int, Boolean> = Caffeine.newBuilder()
        .maximumSize(1_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** World member existence. Key: "memberId:worldId" */
    val worldMemberExists: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** Project production item existence. Key: "itemId:projectId" */
    val projectProductionItemExists: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /** Project dependency existence. Key: "projectId:dependencyId" */
    val projectDependencyExists: Cache<String, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    /**
     * Whether a project's counts follow its chests (MCO-818): the guard `CountsFollowChestsPlugin`
     * runs before every counter press and checklist tick, the two most-pressed buttons.
     * Key: projectId. Dropped after the commit of every write to `projects.storage_tracked`
     * ([onStorageTrackedChanged]); a project id is never reused, so a deleted project's entry
     * only ages out.
     */
    val storageTracked: Cache<Int, Boolean> = Caffeine.newBuilder()
        .maximumSize(2_000)
        .expireAfterWrite(5, TimeUnit.MINUTES)
        .build()

    // ── Tier 2: Reference data ───────────────────────────────────────────

    /** Supported Minecraft versions. Key: "versions" (singleton) */
    val supportedVersions: Cache<String, Any> = Caffeine.newBuilder()
        .maximumSize(1)
        .expireAfterWrite(1, TimeUnit.HOURS)
        .build()

    /**
     * Item-source graph per Minecraft version, built on first use from the
     * persisted resource_source tables. Versions are immutable content-wise, but
     * ingestion (which populates them) now runs in a separate JVM (MCO-171), so
     * [onVersionIngested] in *that* process can never reach this cache. Entries
     * therefore have no TTL of their own; instead every cache hit is checked for
     * staleness against the DB via [versionIngestionEpoch] (MCO-252) — see
     * [app.mcorg.pipeline.minecraft.GetItemSourceGraphForVersionStep]. The LRU
     * bound keeps a handful of active versions hot. Key: version string.
     */
    val itemSourceGraph: Cache<String, CachedItemSourceGraph> = Caffeine.newBuilder()
        .maximumSize(4)
        .build()

    /**
     * Which items a farm can make, per version (MCO-565) — a fixed point over the whole graph,
     * read by every "Worth a farm" line and badge. Keyed by version and checked against the
     * graph's build instant (and the trade donor's) on every hit, so it is rebuilt with the
     * graph after a re-ingest instead of outliving it.
     */
    val renewability: Cache<String, CachedRenewability> = Caffeine.newBuilder()
        .maximumSize(4)
        .build()

    /**
     * The [app.mcorg.engine.plan.UnitCostModel] that ranks sources, per `(graph, supplied)`.
     *
     * Building one is a **whole-graph relaxation** — 1353 items, 6 passes, ~100 ms measured on
     * 1.21.4 — where the `SelectionScorer` it replaced (MCO-521) was free to construct and scored
     * one candidate per call. Two read paths would have paid that repeatedly: plans are re-derived
     * on every read, and the drill renders a source picker *per node*, so an uncached model turns
     * one page load into seconds of relaxation.
     *
     * Keyed by version **and the graph's build instant**, so a re-ingest that rebuilds the graph
     * (MCO-252) cannot leave a model priced against the old one behind; and by the supplied set,
     * because a farm or linked project makes an item free and changes every cost downstream of it.
     *
     * Lives in the web layer for the same reason [CachedItemSourceGraph] does — the engine stays
     * pure and holds no global state; it takes the model as a parameter.
     */
    val unitCostModel: Cache<String, UnitCostModel> = Caffeine.newBuilder()
        .maximumSize(32)
        .expireAfterAccess(30, TimeUnit.MINUTES)
        .build()

    /**
     * Short-lived cache of each version's ingestion-completion epoch
     * (`minecraft_version_ingestion.completed_at`), consulted on every
     * [itemSourceGraph] hit to detect an out-of-process re-ingest (MCO-252).
     * The TTL bounds the cost to at most one small indexed SELECT per version
     * per minute — deliberately request-driven only (no background refresh),
     * so the DB can still autosuspend between requests. Key: version string.
     */
    val versionIngestionEpoch: Cache<String, Instant> = Caffeine.newBuilder()
        .maximumSize(50)
        .expireAfterWrite(60, TimeUnit.SECONDS)
        .build()

    // ── Invalidation helpers ─────────────────────────────────────────────

    fun onVersionIngested(version: String) {
        itemSourceGraph.invalidate(version)
        renewability.invalidate(version)
        versionIngestionEpoch.invalidate(version)
        supportedVersions.invalidateAll()
        logger.debug("Cache: item-source graph for version {} invalidated after ingest", version)
    }

    fun onWorldCreated(worldId: Int) {
        worldExists.put(worldId, true)
        logger.debug("Cache: world {} marked as existing", worldId)
    }

    fun onWorldDeleted(worldId: Int) {
        worldExists.invalidate(worldId)
        // Membership rows go with the world (ON DELETE CASCADE), so their cached answers must too:
        // a cached "is a member" would otherwise outlive the world by up to five minutes.
        worldMemberRole.asMap().keys
            .filter { it.split(':').getOrNull(1) == worldId.toString() }
            .forEach { worldMemberRole.invalidate(it) }
        worldMemberExists.asMap().keys
            .filter { it.substringAfter(':') == worldId.toString() }
            .forEach { worldMemberExists.invalidate(it) }
        logger.debug("Cache: world {} invalidated", worldId)
    }

    fun onProjectCreated(worldId: Int, projectId: Int) {
        projectExists.put("$worldId:$projectId", true)
        logger.debug("Cache: project {}:{} marked as existing", worldId, projectId)
    }

    fun onProjectDeleted(worldId: Int, projectId: Int) {
        projectExists.invalidate("$worldId:$projectId")
        storageTracked.invalidate(projectId)
        logger.debug("Cache: project {}:{} invalidated", worldId, projectId)
    }

    fun onStorageTrackedChanged(projectId: Int) {
        storageTracked.invalidate(projectId)
        logger.debug("Cache: storage tracking for project {} invalidated", projectId)
    }

    fun onTaskCreated(projectId: Int, taskId: Int) {
        taskExists.put("$projectId:$taskId", true)
        logger.debug("Cache: task {}:{} marked as existing", projectId, taskId)
    }

    fun onTaskDeleted(projectId: Int, taskId: Int) {
        taskExists.invalidate("$projectId:$taskId")
        logger.debug("Cache: task {}:{} invalidated", projectId, taskId)
    }

    fun onResourceGatheringCreated(projectId: Int, rgId: Int) {
        resourceGatheringExists.put("$projectId:$rgId", true)
        logger.debug("Cache: resource gathering {}:{} marked as existing", projectId, rgId)
    }

    fun onResourceGatheringDeleted(projectId: Int, rgId: Int) {
        resourceGatheringExists.invalidate("$projectId:$rgId")
        logger.debug("Cache: resource gathering {}:{} invalidated", projectId, rgId)
    }

    fun onMemberRoleChanged(userId: Int, worldId: Int) {
        // Invalidate all role checks for this user+world (any role level)
        worldMemberRole.asMap().keys
            .filter { it.startsWith("$userId:$worldId:") }
            .forEach { worldMemberRole.invalidate(it) }
        worldMemberExists.invalidate("$userId:$worldId")
        logger.debug("Cache: member role for user {} in world {} invalidated", userId, worldId)
    }

    fun onMemberAdded(userId: Int, worldId: Int) {
        worldMemberExists.put("$userId:$worldId", true)
        // A "no" cached before they joined (by a membership gate, or by `/` checking a stale
        // active world) would otherwise refuse them for up to five minutes.
        worldMemberRole.asMap().keys
            .filter { it.startsWith("$userId:$worldId:") }
            .forEach { worldMemberRole.invalidate(it) }
        logger.debug("Cache: member {}:{} marked as existing", userId, worldId)
    }

    fun onMemberRemoved(userId: Int, worldId: Int) {
        onMemberRoleChanged(userId, worldId)
        logger.debug("Cache: member {}:{} removed", userId, worldId)
    }

    fun onIdeaCreated(ideaId: Int) {
        ideaExists.put(ideaId, true)
        logger.debug("Cache: idea {} marked as existing", ideaId)
    }

    fun onIdeaDeleted(ideaId: Int) {
        ideaExists.invalidate(ideaId)
        logger.debug("Cache: idea {} invalidated", ideaId)
    }

    fun onIdeaCommentCreated(ideaId: Int, commentId: Int) {
        ideaCommentExists.put(ideaId to commentId, true)
    }

    fun onIdeaCommentDeleted(ideaId: Int, commentId: Int) {
        ideaCommentExists.invalidate(ideaId to commentId)
    }

    fun onInviteChanged(inviteId: Int) {
        inviteExists.invalidate(inviteId)
    }

    fun onSupportedVersionsChanged() {
        supportedVersions.invalidateAll()
        logger.debug("Cache: supported versions invalidated")
    }

    fun onGlobalRolesChanged(userId: Int) {
        globalRoles.invalidate(userId)
        logger.debug("Cache: global roles invalidated for user {}", userId)
    }

    fun onProjectProductionItemCreated(itemId: Int, projectId: Int) {
        projectProductionItemExists.put("$itemId:$projectId", true)
    }

    fun onProjectProductionItemDeleted(itemId: Int, projectId: Int) {
        projectProductionItemExists.invalidate("$itemId:$projectId")
    }

    fun onProjectDependencyCreated(projectId: Int, dependencyId: Int) {
        projectDependencyExists.put("$projectId:$dependencyId", true)
    }

    fun onProjectDependencyDeleted(projectId: Int, dependencyId: Int) {
        projectDependencyExists.invalidate("$projectId:$dependencyId")
    }

    /** Invalidate all caches. Useful for testing. */
    fun invalidateAll() {
        globalRoles.invalidateAll()
        worldExists.invalidateAll()
        projectExists.invalidateAll()
        taskExists.invalidateAll()
        resourceGatheringExists.invalidateAll()
        worldMemberRole.invalidateAll()
        ideaExists.invalidateAll()
        ideaCommentExists.invalidateAll()
        inviteExists.invalidateAll()
        worldMemberExists.invalidateAll()
        projectProductionItemExists.invalidateAll()
        projectDependencyExists.invalidateAll()
        storageTracked.invalidateAll()
        supportedVersions.invalidateAll()
        itemSourceGraph.invalidateAll()
        renewability.invalidateAll()
        versionIngestionEpoch.invalidateAll()
        logger.info("All caches invalidated")
    }
}

/**
 * [CacheManager.itemSourceGraph] cache value: the built graph plus the wall-clock instant it was
 * built at. Compared against the version's current ingestion epoch on every cache hit (MCO-252) to
 * detect a re-ingest that happened in another process. Lives in the web layer, not `mc-engine` —
 * the graph/scoring core stays untouched.
 */
data class CachedItemSourceGraph(val graph: ItemSourceGraph, val builtAt: Instant)

/**
 * The items a farm can make in a version (MCO-565) — only the set, not the whole
 * `Renewability` with its flattened sources — with the build instants of the graphs it was
 * derived from: its own, and the trade donor's when it borrowed villager trades (both null when
 * it has its own).
 */
data class CachedRenewability(
    val renewable: Set<String>,
    val graphBuiltAt: Instant,
    val donorVersion: String?,
    val donorBuiltAt: Instant?,
)
