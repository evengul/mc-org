package app.mcorg.pipeline.idea.commonsteps

import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.images.releaseImagesOfRemovedWays
import app.mcorg.pipeline.TransactionConnection

/**
 * A mode as submitted, before it has an id.
 *
 * [name] is blank for the implicit single mode — the form never asks for one until a second mode
 * exists, so blank means "the only way this runs" and is stored as
 * [IdeaProductionMode.DEFAULT_MODE_NAME].
 */
data class IdeaProductionModeInput(
    val name: String,
    /** Item id -> rate, or null where the author knows what it makes but not how fast. */
    val rates: Map<String, Int?>,
    val kind: IdeaModeKind = IdeaModeKind.Default,
    /**
     * What this variant costs to build, item id -> quantity. Meaningful only for
     * [IdeaModeKind.BUILD_TIME] modes; a runtime mode does not change what the build cost, so a
     * non-empty map here on a runtime mode is a caller error and is dropped rather than stored
     * (see [requirementsToStore]).
     */
    val requirements: Map<String, Int> = emptyMap(),
    /** What this mode eats per hour while it runs (MCO-452); null where it is not measured. */
    val uses: Map<String, Int?> = emptyMap(),
) {
    /**
     * The requirements this mode should actually own, which is none unless it is build-time.
     *
     * Enforced here rather than by a database constraint: a CHECK cannot see across to
     * `idea_production_modes.kind`, and the invariant has exactly two write paths, both of which
     * come through this file.
     */
    val requirementsToStore: Map<String, Int>
        get() = if (kind == IdeaModeKind.BUILD_TIME) requirements else emptyMap()

    /** Whether saving keeps this mode at all; see [replaceIdeaProductionModes]. */
    val isStored: Boolean
        get() = rates.isNotEmpty() || requirementsToStore.isNotEmpty() || uses.isNotEmpty()
}

/**
 * Whether these modes carry their own material lists, and so *replace* the idea's base list.
 *
 * The base list (`mode_id IS NULL`) and build-time mode lists are alternatives, never both: an
 * idea either has one list, or one per build-time variant. Write paths ask this before inserting a
 * base list, so an idea that describes its variants does not also keep a list belonging to none of
 * them.
 */
fun List<IdeaProductionModeInput>.replaceBaseRequirements(): Boolean =
    any { it.requirementsToStore.isNotEmpty() }

/**
 * The ways a design is saved with, and the name of the way that took the base list, or null when
 * the base list stays the design's own.
 */
data class BaseListOwner(val modes: List<IdeaProductionModeInput>, val wayName: String?)

/**
 * Once a design is built more than one way, the list that was there becomes the first way's
 * (MCO-802, board WA4). Without this, a base list next to a way with its own list belongs to none
 * of the ways ([replaceBaseRequirements]) and is not stored: the author who drops a file on
 * Materials and then adds "built another way" loses the first list on Save.
 *
 * The first way becomes a way to build it, keeping its name, rates and uses; with no name it is the
 * first unused "Way k". When the first way already has a list of its own, the base list becomes a
 * new way in front of it instead. That is the form's empty first block, which parsing drops, or a
 * new file dropped on Materials of a design that already has ways.
 *
 * Nothing changes when the base list is empty or no way has a list, so a design whose ways are all
 * ways to run it keeps its base list. The name is capped to what a file's variant can hold, since
 * the base list's file is tied to this way by it.
 */
fun List<IdeaProductionModeInput>.giveBaseListToFirstWay(base: Map<String, Int>): BaseListOwner {
    if (base.isEmpty() || !replaceBaseRequirements()) return BaseListOwner(this, wayName = null)

    val taken = map { it.name.trim() }.toSet()
    val unusedWayName = generateSequence(1) { it + 1 }.map { "Way $it" }.first { it !in taken }
    val first = first()
    return if (first.requirementsToStore.isEmpty()) {
        val name = first.name.trim().ifBlank { unusedWayName }.take(MAX_WAY_NAME_LENGTH)
        val owner = first.copy(name = name, kind = IdeaModeKind.BUILD_TIME, requirements = base)
        BaseListOwner(listOf(owner) + drop(1), name)
    } else {
        BaseListOwner(listOf(IdeaProductionModeInput(unusedWayName, emptyMap(), IdeaModeKind.BUILD_TIME, base)) + this, unusedWayName)
    }
}

/**
 * What a save stores: the ways, the base list, and what happens to the files' variants.
 * [baseListWay] is the way that took the base list (MCO-802); its files, dropped on Materials, take
 * its name. [oneList] says a way's list became the base list (MCO-805). No way then owns a list, so
 * no file names one. At most one of the two is set.
 */
data class DesignLists(
    val modes: List<IdeaProductionModeInput>,
    val baseList: Map<String, Int>,
    val baseListWay: String?,
    val oneList: Boolean,
)

/**
 * The lists a design is saved with. Two rules, run in this order.
 *
 * First, the base list goes to the first way when another way has its own list
 * ([giveBaseListToFirstWay], MCO-802). That always leaves two ways with lists, so the second rule
 * never undoes it.
 *
 * Second, a design saved with one way, and that way has its own list, is a design with one list
 * (MCO-805, board WR3). One way has nothing to be told apart from, so its list becomes the base
 * list again, and the way becomes a way to run it. It keeps its name, which the form does not show
 * while it is the only way. "One way" counts the ways that will be stored: a block with nothing in
 * it is dropped on save anyway. A way to build it beside ways to run it stays as it is, since the
 * form still shows rows to tell them apart.
 *
 * Without the second rule, removing one of two ways saves a single way to build it. Its list then
 * shows under the way's name on the design page, and its file keeps a variant nothing chooses.
 */
fun List<IdeaProductionModeInput>.listsToSave(base: Map<String, Int>): DesignLists {
    val owner = giveBaseListToFirstWay(base)
    if (owner.wayName != null) return DesignLists(owner.modes, emptyMap(), owner.wayName, oneList = false)

    val only = filter { it.isStored }.singleOrNull()
    if (only == null || only.requirementsToStore.isEmpty()) {
        return DesignLists(this, if (replaceBaseRequirements()) emptyMap() else base, baseListWay = null, oneList = false)
    }
    val modes = map { if (it === only) it.copy(kind = IdeaModeKind.RUNTIME, requirements = emptyMap()) else it }
    return DesignLists(modes, only.requirementsToStore, baseListWay = null, oneList = true)
}

/** What `idea_litematic.variant` holds (V2_108_0). */
private const val MAX_WAY_NAME_LENGTH = 120

/**
 * Replaces an idea's production modes wholesale.
 *
 * Delete-then-insert rather than a diff: modes are identified by name, and a rename is
 * indistinguishable from a delete plus an add without an id the form does not carry. The rows are
 * few (one mode for almost every idea, six for the worst case anyone has described) and always
 * written inside the caller's transaction, so the churn costs nothing and the alternative would be
 * a merge whose only purpose is preserving surrogate ids nothing references.
 *
 * Modes with nothing in them are dropped: a named way of running a farm that produces nothing is a
 * form artefact, not a fact about the farm. Since MCO-463 "nothing" means neither rates *nor*
 * requirements — a build-time variant whose output nobody timed is still a real variant, because
 * it still says what building it costs. A mode that only says what it uses is kept for the same
 * reason (MCO-452).
 *
 * Modes that resolve to the *same* name are merged rather than inserted twice, which would violate
 * `UNIQUE (idea_id, name)` and roll the whole publish back. The form rejects this case with a
 * field-level message (`ValidateIdeaProductionsStep`), but a bodyless publish re-publishes stored
 * draft JSON without re-validating it, so the collision has to be survivable here too. Merging is
 * the non-lossy reading: two modes claiming the same name claim to be the same way of running the
 * farm, so their items combine, and the faster of two rates for one item wins — consistent with
 * [app.mcorg.domain.model.idea.bestRateFor], which already answers "how fast, at best".
 *
 * The design's images are tied to its ways by name (MCO-843), so once the ways are written, an image
 * whose way is gone goes back to "All ways" ([releaseImagesOfRemovedWays]).
 */
suspend fun replaceIdeaProductionModes(
    ideaId: Int,
    modes: List<IdeaProductionModeInput>,
    connection: TransactionConnection,
): Result<AppFailure.DatabaseError, Unit> {
    val written = writeIdeaProductionModes(ideaId, modes, connection)
    if (written is Result.Failure) return written
    return releaseImagesOfRemovedWays(ideaId, connection)
}

private suspend fun writeIdeaProductionModes(
    ideaId: Int,
    modes: List<IdeaProductionModeInput>,
    connection: TransactionConnection,
): Result<AppFailure.DatabaseError, Unit> {
    val cleared = DatabaseSteps.update<Int>(
        SafeSQL.delete("DELETE FROM idea_production_modes WHERE idea_id = ?"),
        parameterSetter = { statement, id -> statement.setInt(1, id) },
        transactionConnection = connection,
    ).process(ideaId)
    if (cleared is Result.Failure) return cleared

    val populated = modes
        .filter { it.isStored }
        .mergeByResolvedName()
    if (populated.isEmpty()) return Result.success(Unit)

    populated.forEachIndexed { index, mode ->
        val modeIdResult = DatabaseSteps.query<Unit, Int?>(
            SafeSQL.insert(
                "INSERT INTO idea_production_modes (idea_id, name, position, kind) VALUES (?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { statement, _ ->
                statement.setInt(1, ideaId)
                // Already resolved by mergeByResolvedName — blank became DEFAULT_MODE_NAME there.
                statement.setString(2, mode.name)
                statement.setInt(3, index)
                statement.setString(4, mode.kind.name)
            },
            resultMapper = { rs -> if (rs.next()) rs.getInt("id") else null },
            transactionConnection = connection,
        ).process(Unit)

        val modeId = when (modeIdResult) {
            is Result.Success -> modeIdResult.value ?: return Result.failure(AppFailure.DatabaseError.NotFound)
            is Result.Failure -> return modeIdResult
        }

        val rates = DatabaseSteps.batchUpdate<Pair<String, Int?>>(
            SafeSQL.insert(
                "INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"
            ),
            parameterSetter = { statement, (itemId, rate) ->
                statement.setInt(1, modeId)
                statement.setString(2, itemId)
                if (rate == null) statement.setNull(3, java.sql.Types.INTEGER) else statement.setInt(3, rate)
            },
            transactionConnection = connection,
        ).process(mode.rates.toList())
        if (rates is Result.Failure) return rates

        // What it eats while it runs, in its own table so no producer lookup can read it as
        // something the farm makes (V2_106_0).
        if (mode.uses.isNotEmpty()) {
            val uses = DatabaseSteps.batchUpdate<Pair<String, Int?>>(
                SafeSQL.insert(
                    "INSERT INTO idea_production_uses (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"
                ),
                parameterSetter = { statement, (itemId, rate) ->
                    statement.setInt(1, modeId)
                    statement.setString(2, itemId)
                    if (rate == null) statement.setNull(3, java.sql.Types.INTEGER) else statement.setInt(3, rate)
                },
                transactionConnection = connection,
            ).process(mode.uses.toList())
            if (uses is Result.Failure) return uses
        }

        // A build-time mode's own material list, replacing the idea's base list rather than adding
        // to it (V2_61_0). Runtime modes never reach here — requirementsToStore is empty for them.
        val requirements = mode.requirementsToStore
        if (requirements.isNotEmpty()) {
            val stored = DatabaseSteps.batchUpdate<Pair<String, Int>>(
                SafeSQL.insert(
                    "INSERT INTO idea_item_requirements (idea_id, item_id, quantity, mode_id) VALUES (?, ?, ?, ?)"
                ),
                parameterSetter = { statement, (itemId, quantity) ->
                    statement.setInt(1, ideaId)
                    statement.setString(2, itemId)
                    statement.setInt(3, quantity)
                    statement.setInt(4, modeId)
                },
                chunkSize = 500,
                transactionConnection = connection,
            ).process(requirements.toList())
            if (stored is Result.Failure) return stored
        }
    }

    return Result.success(Unit)
}

/**
 * Collapses modes sharing a resolved name into one, preserving first-seen order.
 *
 * Blank resolves to [IdeaProductionMode.DEFAULT_MODE_NAME] first, so two unnamed modes are one
 * collision rather than two rows the unique index would reject. Where both carry the same item, the
 * higher rate wins and a measured rate beats an unmeasured one — a null here means "never timed",
 * not "zero", so it must never displace a real number.
 *
 * Two further fields merge since MCO-463, on the same "take the stronger claim" reading:
 *
 *  - **kind** — [IdeaModeKind.BUILD_TIME] wins. It is the claim that carries consequences (its own
 *    material list, a choice forced at import), and silently demoting it to runtime would drop
 *    requirements on the floor at the next write.
 *  - **requirements** — the larger quantity wins, per item. Same argument as rates: two modes
 *    claiming one name claim to be one variant, and under-stating what it costs to build is the
 *    more expensive way to be wrong.
 *  - **uses** (MCO-452) — the rates rule exactly: a measured rate beats an unmeasured one, and the
 *    higher of two wins, for the same under-stating reason.
 */
internal fun List<IdeaProductionModeInput>.mergeByResolvedName(): List<IdeaProductionModeInput> =
    fold(LinkedHashMap<String, IdeaProductionModeInput>()) { acc, mode ->
        val name = mode.name.trim().ifBlank { IdeaProductionMode.DEFAULT_MODE_NAME }
        val existing = acc[name]
        acc[name] = if (existing == null) {
            mode.copy(name = name)
        } else {
            val rates = existing.rates.mergeRates(mode.rates)
            val uses = existing.uses.mergeRates(mode.uses)
            val requirements = existing.requirements.toMutableMap()
            mode.requirements.forEach { (itemId, quantity) ->
                requirements[itemId] = maxOf(requirements[itemId] ?: 0, quantity)
            }
            val kind = if (existing.kind == IdeaModeKind.BUILD_TIME || mode.kind == IdeaModeKind.BUILD_TIME) {
                IdeaModeKind.BUILD_TIME
            } else {
                existing.kind
            }
            existing.copy(rates = rates, requirements = requirements, kind = kind, uses = uses)
        }
        acc
    }.values.toList()

/** Per item, the higher rate, where a measured rate always beats an unmeasured (null) one. */
private fun Map<String, Int?>.mergeRates(other: Map<String, Int?>): Map<String, Int?> {
    val merged = toMutableMap()
    other.forEach { (itemId, rate) ->
        val current = merged[itemId]
        merged[itemId] = when {
            !merged.containsKey(itemId) -> rate
            current == null -> rate
            rate == null -> current
            else -> maxOf(current, rate)
        }
    }
    return merged
}

/**
 * An idea's production modes, in the author's order, each with its rates, kind and — for build-time
 * modes — its own material list.
 *
 * Two queries rather than one. A second `LEFT JOIN` onto `idea_item_requirements` would multiply
 * rows (every rate against every requirement: five rates and three hundred materials is fifteen
 * hundred rows to rebuild two maps from). The maps would still come out right, since duplicates
 * collapse on insert, but paying a cartesian product to avoid a round trip on a handful of rows is
 * the wrong trade — and the join that reads correct but computes nonsense is exactly the kind of
 * thing nobody revisits later.
 */
data class GetIdeaProductionModesStep(val ideaId: Int) :
    Step<Unit, AppFailure.DatabaseError, List<IdeaProductionMode>> {

    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, List<IdeaProductionMode>> {
        val ratesResult = ratesQuery.process(Unit)
        val modes = when (ratesResult) {
            is Result.Success -> ratesResult.value
            is Result.Failure -> return ratesResult
        }
        if (modes.isEmpty()) return Result.success(modes)

        // A third query for the same reason as the second: a join onto uses would multiply every
        // rate by every use. Before the build-time early return below, which every design without
        // variants takes.
        val usesResult = usesQuery.process(Unit)
        val withUses = when (usesResult) {
            is Result.Success -> modes.map { mode -> usesResult.value[mode.id]?.let { mode.copy(uses = it) } ?: mode }
            is Result.Failure -> return usesResult
        }

        // Only build-time modes can own a material list, so an idea with none — every idea in the
        // bank before MCO-463 — needs no requirements query.
        if (withUses.none { it.isBuildTime }) return Result.success(withUses)

        val requirementsResult = requirementsQuery.process(Unit)
        val requirements = when (requirementsResult) {
            is Result.Success -> requirementsResult.value
            is Result.Failure -> return requirementsResult
        }
        return Result.success(
            withUses.map { mode ->
                val own = requirements[mode.id]
                if (own == null) mode else mode.copy(requirements = own)
            }
        )
    }

    private val ratesQuery = DatabaseSteps.query<Unit, List<IdeaProductionMode>>(
        sql = SafeSQL.select(
            """
            SELECT m.id, m.name, m.position, m.kind, r.item_id, r.rate_per_hour
            FROM idea_production_modes m
            LEFT JOIN idea_production_rates r ON r.mode_id = m.id
            WHERE m.idea_id = ?
            ORDER BY m.position, m.id, r.item_id
            """.trimIndent()
        ),
        parameterSetter = { statement, _ -> statement.setInt(1, ideaId) },
        resultMapper = { rs ->
            // LEFT JOIN so a mode with no rates still arrives; the row then carries a null
            // item and contributes nothing but the mode itself. Since MCO-463 that is a real
            // case rather than a degenerate one — a build-time variant can state what it costs
            // without anyone having timed what it makes.
            val byId = linkedMapOf<Int, IdeaProductionMode>()
            while (rs.next()) {
                val id = rs.getInt("id")
                val mode = byId.getOrPut(id) {
                    IdeaProductionMode(
                        id = id,
                        name = rs.getString("name"),
                        position = rs.getInt("position"),
                        rates = emptyMap(),
                        kind = IdeaModeKind.fromOrDefault(rs.getString("kind")),
                    )
                }
                val itemId = rs.getString("item_id")
                if (itemId != null) {
                    // getInt returns 0 for SQL NULL, and 0 is not what a missing rate means —
                    // wasNull is the only way to tell "unmeasured" from a real zero.
                    val rate = rs.getInt("rate_per_hour").takeUnless { rs.wasNull() }
                    byId[id] = mode.copy(rates = mode.rates + (itemId to rate))
                }
            }
            byId.values.toList()
        }
    )

    /** Mode id -> what that mode uses per hour, null where unmeasured. */
    private val usesQuery = DatabaseSteps.query<Unit, Map<Int, Map<String, Int?>>>(
        sql = SafeSQL.select(
            """
            SELECT u.mode_id, u.item_id, u.rate_per_hour
            FROM idea_production_uses u
            JOIN idea_production_modes m ON m.id = u.mode_id
            WHERE m.idea_id = ?
            ORDER BY u.item_id
            """.trimIndent()
        ),
        parameterSetter = { statement, _ -> statement.setInt(1, ideaId) },
        resultMapper = { rs ->
            val byMode = mutableMapOf<Int, MutableMap<String, Int?>>()
            while (rs.next()) {
                val rate = rs.getInt("rate_per_hour").takeUnless { rs.wasNull() }
                byMode.getOrPut(rs.getInt("mode_id")) { linkedMapOf() }[rs.getString("item_id")] = rate
            }
            byMode
        }
    )

    /** Mode id -> that build-time mode's material list. */
    private val requirementsQuery = DatabaseSteps.query<Unit, Map<Int, Map<String, Int>>>(
        sql = SafeSQL.select(
            """
            SELECT r.mode_id, r.item_id, r.quantity
            FROM idea_item_requirements r
            JOIN idea_production_modes m ON m.id = r.mode_id
            WHERE m.idea_id = ?
            ORDER BY r.quantity DESC
            """.trimIndent()
        ),
        parameterSetter = { statement, _ -> statement.setInt(1, ideaId) },
        resultMapper = { rs ->
            val byMode = mutableMapOf<Int, MutableMap<String, Int>>()
            while (rs.next()) {
                byMode.getOrPut(rs.getInt("mode_id")) { linkedMapOf() }[rs.getString("item_id")] =
                    rs.getInt("quantity")
            }
            byMode
        }
    )
}
