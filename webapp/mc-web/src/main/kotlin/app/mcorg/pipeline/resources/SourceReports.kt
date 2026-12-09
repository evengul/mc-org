package app.mcorg.pipeline.resources

import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.SourceRanking
import app.mcorg.engine.plan.TagAssumption
import app.mcorg.engine.plan.TagMemberRanking
import app.mcorg.engine.plan.TargetTree
import app.mcorg.engine.plan.UnitCostModel
import java.util.Locale
import app.mcorg.logging.redacted
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant

/**
 * What a player says is wrong with a step of the plan (MCO-249). The labels are what the form shows.
 */
enum class SourceReportKind(val label: String) {
    WRONG_SOURCE("This source is wrong"),
    SHOULD_BE_CRAFTABLE("It should be craftable"),
    SHOULD_NOT_BE_BLOCKED("It shouldn't be blocked"),
    OTHER("Something else"),
}

/** The longest note a report keeps; the column's CHECK says the same. */
const val SOURCE_REPORT_NOTE_MAX = 1000

/** How many ranked alternatives a report writes down. Enough to see where the pick sat. */
private const val ALTERNATIVES_SHOWN = 10

/** Whether the node's source was the planner's pick or the player's own answer. */
enum class SourceChosenBy { PLANNER, PLAYER }

/**
 * The plan as it stood for one node when the report was sent, written down as text for triage.
 * Built on the server from a fresh derivation; nothing here comes from the request.
 */
data class SourceReportSnapshot(
    val minecraftVersion: String,
    val targetItemId: String,
    val itemId: String,
    val itemName: String,
    val nodeStatus: String,
    /** The source's key (`type:filename`), "supplied by <farm>", or null for a blocked node or an open tag. */
    val chosenSource: String?,
    val chosenBy: SourceChosenBy,
    val alternatives: String,
    val overrides: String,
    /** `cost-diagnostics why` for the item, or null when the item is a tag or there is no model. */
    val costBreakdown: String?,
)

/**
 * Writes down [node] as the plan has it.
 *
 * [model] must be the plan's own (`graphAndCostModel`): built with the project's supply, so the
 * alternatives are priced the way the planner priced them. Read-only — it is asked, never changed.
 */
fun snapshotSourceReport(
    minecraftVersion: String,
    targetItemId: String,
    node: TargetTree,
    overrides: PlanOverrides,
    assumptions: List<TagAssumption>,
    graph: ItemSourceGraph?,
    model: UnitCostModel?,
): SourceReportSnapshot {
    val itemId = node.item.id
    // Only a pinned source is the player's choice of *how*. Answering a tag with this item chose
    // *which* item, and its source is still the planner's pick; the answer is in `overrides`.
    val playerChose = itemId in overrides.sourceByItem
    return SourceReportSnapshot(
        minecraftVersion = minecraftVersion,
        targetItemId = targetItemId,
        itemId = itemId,
        itemName = node.item.name,
        nodeStatus = node.status.name,
        // A supplied line has no graph source: the farm or project that supplies it is the choice.
        chosenSource = node.source?.getKey() ?: node.supply?.let { "supplied by ${it.label}" },
        chosenBy = if (playerChose) SourceChosenBy.PLAYER else SourceChosenBy.PLANNER,
        alternatives = alternativesText(node, graph, model),
        overrides = overridesText(overrides, assumptions),
        costBreakdown = if (graph != null && model != null && node.item !is MinecraftTag) {
            costBreakdownLines(graph, model, node.item).joinToString("\n")
        } else null,
    )
}

private fun alternativesText(node: TargetTree, graph: ItemSourceGraph?, model: UnitCostModel?): String {
    if (graph == null) return "No graph for this version."
    val item = node.item
    if (item is MinecraftTag) {
        val ranked = TagMemberRanking.rank(graph, item.content, costModel = model)
        if (ranked.isEmpty()) return "The tag has no members."
        return ranked.take(ALTERNATIVES_SHOWN).mapIndexed { i, rm ->
            "#${i + 1}  ${formatCostMinutes(rm.cost)}  ${rm.member.id}" +
                (rm.bestSource?.let { "  via ${costMethod(it)}  ${it.filename}" } ?: "")
        }.withOverflow(ranked.size).joinToString("\n")
    }
    val ranked = SourceRanking.rankSources(graph, item, costModel = model)
    if (ranked.isEmpty()) return "No sources in the graph."
    val chosen = node.source?.getKey()
    return ranked.take(ALTERNATIVES_SHOWN).map { rs ->
        "#${rs.rank + 1}  ${formatCostMinutes(rs.cost)}  ${costMethod(rs.source)}  ${rs.source.filename}" +
            if (rs.source.getKey() == chosen) "  [chosen]" else ""
    }.withOverflow(ranked.size).joinToString("\n")
}

private fun List<String>.withOverflow(total: Int): List<String> =
    if (total > size) this + "(${total - size} more)" else this

private fun overridesText(overrides: PlanOverrides, assumptions: List<TagAssumption>): String {
    val lines = buildList {
        overrides.sourceByItem.toSortedMap().forEach { (item, source) -> add("pinned  $item -> $source") }
        overrides.tagMember.toSortedMap().forEach { (tag, member) -> add("answered  $tag -> $member") }
        assumptions.sortedBy { it.tagId }.forEach {
            add("answered for you  ${it.tagId} -> ${it.memberId}  (%.1f%% of the plan)".format(Locale.ROOT, it.shareOfPlan * 100))
        }
    }
    return lines.ifEmpty { listOf("None") }.joinToString("\n")
}

data class SaveSourceReportInput(
    val worldId: Int,
    val projectId: Int,
    val reporterUserId: Int,
    val kind: SourceReportKind,
    val note: String?,
    val snapshot: SourceReportSnapshot,
) {
    /** [note] is free text a player typed. */
    override fun toString(): String =
        "SaveSourceReportInput(worldId=$worldId, projectId=$projectId, reporterUserId=$reporterUserId, " +
            "kind=$kind, note=${redacted(note)}, itemId=${snapshot.itemId})"
}

/** Whether a save added a report or updated the player's open one for the same line. */
enum class SourceReportSaved { NEW, UPDATED }

/**
 * Records a report, or updates the reporter's open report on the same project and item.
 *
 * One open report per player and line is the dedupe: pressing Send twice, or coming back after a
 * re-ingest, refreshes the snapshot rather than queueing a second copy. A second report with no
 * note keeps the first one's, since what the player said is the part triage cannot re-derive. Across players and
 * projects, the admin queue groups instead ([GetOpenSourceReportGroupsStep]).
 */
object SaveSourceReportStep : Step<SaveSourceReportInput, AppFailure.DatabaseError, SourceReportSaved> {
    private val upsert = DatabaseSteps.query<SaveSourceReportInput, SourceReportSaved>(
        SafeSQL.insert(
            """
            INSERT INTO source_report (
                world_id, project_id, reporter_user_id, minecraft_version, target_item_id, item_id, item_name,
                kind, note, node_status, chosen_source, chosen_by, alternatives, overrides, cost_breakdown
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (reporter_user_id, project_id, item_id) WHERE resolved_at IS NULL
            DO UPDATE SET
                minecraft_version = EXCLUDED.minecraft_version,
                target_item_id = EXCLUDED.target_item_id,
                item_name = EXCLUDED.item_name,
                kind = EXCLUDED.kind,
                note = COALESCE(EXCLUDED.note, source_report.note),
                node_status = EXCLUDED.node_status,
                chosen_source = EXCLUDED.chosen_source,
                chosen_by = EXCLUDED.chosen_by,
                alternatives = EXCLUDED.alternatives,
                overrides = EXCLUDED.overrides,
                cost_breakdown = EXCLUDED.cost_breakdown,
                updated_at = now()
            RETURNING (xmax = 0) AS inserted
            """
        ),
        parameterSetter = { st, input ->
            val s = input.snapshot
            st.setInt(1, input.worldId)
            st.setInt(2, input.projectId)
            st.setInt(3, input.reporterUserId)
            st.setString(4, s.minecraftVersion)
            st.setString(5, s.targetItemId)
            st.setString(6, s.itemId)
            st.setString(7, s.itemName)
            st.setString(8, input.kind.name)
            if (input.note != null) st.setString(9, input.note) else st.setNull(9, Types.VARCHAR)
            st.setString(10, s.nodeStatus)
            if (s.chosenSource != null) st.setString(11, s.chosenSource) else st.setNull(11, Types.VARCHAR)
            st.setString(12, s.chosenBy.name)
            st.setString(13, s.alternatives)
            st.setString(14, s.overrides)
            if (s.costBreakdown != null) st.setString(15, s.costBreakdown) else st.setNull(15, Types.VARCHAR)
        },
        resultMapper = { rs ->
            if (rs.next() && rs.getBoolean("inserted")) SourceReportSaved.NEW else SourceReportSaved.UPDATED
        },
    )

    override suspend fun process(input: SaveSourceReportInput) = upsert.process(input)
}

/** One player's report inside a group, for the admin queue. */
data class SourceReportEntry(
    val id: Int,
    val kind: SourceReportKind,
    val note: String?,
    val chosenBy: SourceChosenBy,
    val reporterUsername: String?,
    val worldId: Int,
    val projectId: Int?,
    val projectName: String?,
    /** When the player first reported this line; a repeat report does not move it. */
    val reportedAt: Instant,
) {
    override fun toString(): String =
        "SourceReportEntry(id=$id, kind=$kind, note=${redacted(note)}, chosenBy=$chosenBy, projectId=$projectId)"
}

/**
 * Open reports about the same source for the same item in the same version: one line to triage.
 * The snapshot shown is the latest report's, since the plan it describes is the most current.
 */
data class SourceReportGroup(
    val minecraftVersion: String,
    val itemId: String,
    val itemName: String,
    val nodeStatus: String,
    val chosenSource: String?,
    val alternatives: String,
    val overrides: String,
    val costBreakdown: String?,
    val reports: List<SourceReportEntry>,
) {
    val firstReportedAt: Instant get() = reports.minOf { it.reportedAt }
}

/** The key a group is resolved by; also what the admin's Resolve button sends back. */
data class SourceReportGroupKey(val minecraftVersion: String, val itemId: String, val chosenSource: String?)

/** Every open report, grouped, oldest group first: the order they should be dealt with. */
object GetOpenSourceReportGroupsStep : Step<Unit, AppFailure.DatabaseError, List<SourceReportGroup>> {
    private data class Row(
        val key: SourceReportGroupKey,
        val itemName: String,
        val nodeStatus: String,
        val alternatives: String,
        val overrides: String,
        val costBreakdown: String?,
        val entry: SourceReportEntry,
    )

    private val select = DatabaseSteps.query<Unit, List<SourceReportGroup>>(
        SafeSQL.select(
            """
            SELECT r.id, r.minecraft_version, r.item_id, r.item_name, r.kind, r.note, r.node_status,
                   r.chosen_source, r.chosen_by, r.alternatives, r.overrides, r.cost_breakdown,
                   r.world_id, r.project_id, r.created_at, r.updated_at, p.name AS project_name, m.username AS reporter_username
            FROM source_report r
            LEFT JOIN projects p ON p.id = r.project_id
            LEFT JOIN minecraft_profiles m ON m.user_id = r.reporter_user_id
            WHERE r.resolved_at IS NULL
            ORDER BY r.updated_at DESC, r.id DESC
            """
        ),
        resultMapper = { rs ->
            val rows = buildList {
                while (rs.next()) {
                    val projectId = rs.getInt("project_id").takeUnless { rs.wasNull() }
                    add(
                        Row(
                            key = SourceReportGroupKey(rs.getString("minecraft_version"), rs.getString("item_id"), rs.getString("chosen_source")),
                            itemName = rs.getString("item_name"),
                            nodeStatus = rs.getString("node_status"),
                            alternatives = rs.getString("alternatives"),
                            overrides = rs.getString("overrides"),
                            costBreakdown = rs.getString("cost_breakdown"),
                            entry = SourceReportEntry(
                                id = rs.getInt("id"),
                                kind = SourceReportKind.valueOf(rs.getString("kind")),
                                note = rs.getString("note"),
                                chosenBy = SourceChosenBy.valueOf(rs.getString("chosen_by")),
                                reporterUsername = rs.getString("reporter_username"),
                                worldId = rs.getInt("world_id"),
                                projectId = projectId,
                                projectName = rs.getString("project_name"),
                                reportedAt = rs.getTimestamp("created_at").toInstant(),
                            ),
                        )
                    )
                }
            }
            // Newest first, so each group's first row is the latest snapshot.
            rows.groupBy { it.key }.map { (key, group) ->
                val latest = group.first()
                SourceReportGroup(
                    minecraftVersion = key.minecraftVersion,
                    itemId = key.itemId,
                    itemName = latest.itemName,
                    nodeStatus = latest.nodeStatus,
                    chosenSource = key.chosenSource,
                    alternatives = latest.alternatives,
                    overrides = latest.overrides,
                    costBreakdown = latest.costBreakdown,
                    reports = group.map { it.entry },
                )
            }.sortedBy { it.firstReportedAt }
        },
    )

    override suspend fun process(input: Unit) = select.process(input)
}

/**
 * Closes every open report in a group. Closing clears the note: once the operator has acted,
 * nothing a player typed is kept. [AppFailure.DatabaseError.NotFound] when nothing was open.
 */
object ResolveSourceReportGroupStep : Step<SourceReportGroupKey, AppFailure.DatabaseError, Unit> {
    private val resolve = DatabaseSteps.update<SourceReportGroupKey>(
        SafeSQL.update(
            """
            UPDATE source_report SET resolved_at = ?, note = NULL
            WHERE resolved_at IS NULL
              AND minecraft_version = ?
              AND item_id = ?
              AND chosen_source IS NOT DISTINCT FROM ?
            """
        ),
        parameterSetter = { st, key ->
            st.setTimestamp(1, Timestamp.from(Instant.now()))
            st.setString(2, key.minecraftVersion)
            st.setString(3, key.itemId)
            if (key.chosenSource != null) st.setString(4, key.chosenSource) else st.setNull(4, Types.VARCHAR)
        },
    )

    override suspend fun process(input: SourceReportGroupKey): Result<AppFailure.DatabaseError, Unit> =
        resolve.process(input).flatMap { if (it > 0) Result.success(Unit) else Result.failure(AppFailure.DatabaseError.NotFound) }
}
