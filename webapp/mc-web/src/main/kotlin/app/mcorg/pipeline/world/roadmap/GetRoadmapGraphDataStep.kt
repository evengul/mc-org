package app.mcorg.pipeline.world.roadmap

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure

/**
 * The two things the graph view needs that [GetWorldRoadMapStep] does not carry (MCO-469):
 * the terminal project's plan totals, and what is left to gather by hand.
 *
 * Producers are **not** read here — they roll up out of [Roadmap.edges], which already carries
 * per-edge quantities (MCO-316) and already agrees with what the rest of the page reads. Querying
 * them again would be a second derivation of the same fact, which is the class of bug MCO-461
 * and MCO-466 were both filed for.
 *
 * Decorates a page that already renders: every failure degrades to "no numbers on the terminal
 * panel", never to no page. Same posture as the plan's own decorations.
 */
data class GetRoadmapGraphDataStep(val terminalProjectIds: Set<Int>) :
    Step<Unit, AppFailure.DatabaseError, Map<Int, RoadmapGraphData>> {

    /**
     * Every drawn goal's totals in one statement (MCO-822): it was one per goal, in series. A goal
     * with no stored demand has no row, and reads as [RoadmapGraphData.EMPTY].
     */
    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, Map<Int, RoadmapGraphData>> =
        if (terminalProjectIds.isEmpty()) {
            Result.success(emptyMap())
        } else {
            DatabaseSteps.query<Unit, Map<Int, RoadmapGraphData>>(
                sql = SafeSQL.select(
                    """
                    SELECT
                      d.project_id,
                      COALESCE(SUM(d.quantity) FILTER (WHERE d.node_status = 'SUPPLIED'), 0)    AS from_farms,
                      COALESCE(SUM(d.quantity) FILTER (WHERE d.node_status = 'RAW_GATHER'), 0)  AS by_hand,
                      COUNT(*) FILTER (WHERE d.activity_group = 'CRAFT')                        AS craft_rows,
                      COUNT(*) FILTER (WHERE d.activity_group = 'NEEDS_ATTENTION')              AS open_questions
                    FROM project_demand d
                    WHERE d.project_id = ANY(?)
                    GROUP BY d.project_id
                    """.trimIndent()
                ),
                parameterSetter = { statement, _ ->
                    statement.setArray(1, statement.connection.createArrayOf("integer", terminalProjectIds.toTypedArray()))
                },
                resultMapper = { rs ->
                    buildMap {
                        while (rs.next()) {
                            put(
                                rs.getInt("project_id"),
                                RoadmapGraphData(
                                    fromFarms = rs.getLong("from_farms"),
                                    byHand = rs.getLong("by_hand"),
                                    craftRows = rs.getInt("craft_rows"),
                                    openQuestions = rs.getInt("open_questions"),
                                ),
                            )
                        }
                    }
                }
            ).process(input)
        }
}

data class RoadmapGraphData(
    val fromFarms: Long,
    val byHand: Long,
    val craftRows: Int,
    val openQuestions: Int,
) {
    companion object {
        val EMPTY = RoadmapGraphData(0, 0, 0, 0)
    }
}

/** One raw material a goal leaves to be gathered by hand. */
data class HandMaterial(val itemId: String, val name: String, val quantity: Long)

/**
 * Everything each of [terminalProjectIds] leaves to gather by hand, one row per material.
 *
 * All of them rather than the largest two: with more than one goal the by-hand node
 * speaks for all of them at once (MCO-563), and neither its material count nor its two largest
 * materials can be added up from per-project answers — a material both projects need would be
 * counted twice. [handGatheredOf] combines the rows instead.
 */
data class GetHandMaterialsStep(val terminalProjectIds: Set<Int>) :
    Step<Unit, AppFailure.DatabaseError, Map<Int, List<HandMaterial>>> {

    /** Every drawn goal's rows in one statement (MCO-822); a goal with none is absent. */
    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, Map<Int, List<HandMaterial>>> =
        if (terminalProjectIds.isEmpty()) {
            Result.success(emptyMap())
        } else {
            DatabaseSteps.query<Unit, Map<Int, List<HandMaterial>>>(
                sql = SafeSQL.select(
                    """
                    SELECT d.project_id, d.item_id, d.item_name, d.quantity
                    FROM project_demand d
                    WHERE d.project_id = ANY(?)
                      AND d.node_status = 'RAW_GATHER'
                    """.trimIndent()
                ),
                parameterSetter = { statement, _ ->
                    statement.setArray(1, statement.connection.createArrayOf("integer", terminalProjectIds.toTypedArray()))
                },
                resultMapper = { rs ->
                    val byProject = mutableMapOf<Int, MutableList<HandMaterial>>()
                    while (rs.next()) {
                        val name = rs.getString("item_name")
                        byProject.getOrPut(rs.getInt("project_id")) { mutableListOf() }
                            .add(HandMaterial(rs.getString("item_id") ?: name, name, rs.getLong("quantity")))
                    }
                    byProject
                }
            ).process(input)
        }
}

/** A project's declared gathering: how much is collected of how much is required. */
data class GatherProgress(val collected: Long, val required: Long) {
    val percent: Int get() = if (required > 0) ((collected * 100) / required).toInt() else 0
}

/**
 * How much of each project's declared gathering is actually collected, for every project in the
 * world that declares any.
 *
 * Separate from [GetRoadmapGraphDataStep] because it reads declared rows rather than derived
 * demand: progress is recorded against `resource_gathering`, which is what the Execute view
 * counts, so the numbers here and the one on the project page come from one source.
 *
 * One definition for every surface on the roadmap: the final-project panels' percentage and the
 * gathered / required on every other row (MCO-692). Ignored rows do not count, and nothing counts
 * past what was required. The Projects tab summed both raw, so a row could read more than done.
 */
data class GetGatherProgressStep(val worldId: Int) :
    Step<Unit, AppFailure.DatabaseError, Map<Int, GatherProgress>> {

    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, Map<Int, GatherProgress>> =
        DatabaseSteps.query<Unit, Map<Int, GatherProgress>>(
            sql = SafeSQL.select(
                """
                SELECT
                  rg.project_id,
                  SUM(rg.required)                                  AS required,
                  SUM(LEAST(COALESCE(p.collected, 0), rg.required)) AS collected
                FROM resource_gathering rg
                JOIN projects pr ON pr.id = rg.project_id
                LEFT JOIN resource_gathering_progress p
                       ON p.project_id = rg.project_id AND p.item_id = rg.item_id
                WHERE pr.world_id = ?
                  AND rg.ignored = FALSE
                GROUP BY rg.project_id
                """.trimIndent()
            ),
            parameterSetter = { statement, _ -> statement.setInt(1, worldId) },
            resultMapper = { rs ->
                buildMap {
                    while (rs.next()) {
                        put(rs.getInt("project_id"), GatherProgress(rs.getLong("collected"), rs.getLong("required")))
                    }
                }
            }
        ).process(input)
}

/**
 * Finished farms feeding any of [terminalProjectIds], rolled up per producer.
 *
 * Reads the roadmap's own edges rather than the database — see the note on
 * [GetRoadmapGraphDataStep]. Only `DONE` producers qualify: the supply column's claim is that
 * nothing in it is waiting on anything, so an unfinished farm belongs in the sequence band
 * instead, however much it will eventually produce.
 *
 * A farm feeding two goals is still one node in the column (MCO-563);
 * [RoadmapGraphLayout.Producer.itemsByTerminal] carries what it sends to each, which is what
 * each of its lines is drawn from.
 */
fun producersOf(roadmap: Roadmap, terminalProjectIds: Set<Int>): List<RoadmapGraphLayout.Producer> =
    rollUpProducers(roadmap) { it.fromNodeId in terminalProjectIds }

/**
 * Every finished producer in the world, whoever it feeds.
 *
 * The graph column is necessarily about one terminal project, but the *page* must not lose
 * projects because of that choice: a world with two independent builds has farms feeding the
 * one the graph did not pick, and they would otherwise appear in no section at all. The
 * "Producing" grid is therefore a superset of the column, which is also the honest reading of
 * its heading — these are the farms that are done and still feeding the roadmap.
 */
fun allProducersOf(roadmap: Roadmap): List<RoadmapGraphLayout.Producer> =
    rollUpProducers(roadmap) { true }

/**
 * Rolls matching edges up per producing project.
 *
 * Only `DONE` producers qualify: the supply column's claim is that nothing in it is waiting on
 * anything, so an unfinished farm belongs in the sequence band instead, however much it will
 * eventually produce.
 */
private fun rollUpProducers(
    roadmap: Roadmap,
    matches: (app.mcorg.domain.model.world.RoadmapEdge) -> Boolean,
): List<RoadmapGraphLayout.Producer> {
    val doneIds = roadmap.nodes
        .filter { it.state == ProjectState.DONE }
        .mapTo(mutableSetOf()) { it.projectId }

    return roadmap.edges
        .filter(matches)
        .filter { it.toNodeId in doneIds }
        .groupBy { it.toNodeId }
        .map { (producerId, producerEdges) ->
            val largest = producerEdges
                .filter { it.itemName != null }
                .maxByOrNull { it.quantity ?: Long.MIN_VALUE }
            RoadmapGraphLayout.Producer(
                projectId = producerId,
                name = producerEdges.first().toNodeName,
                items = producerEdges.sumOf { it.quantity ?: 0L },
                edges = producerEdges.size,
                largestItemName = largest?.itemName,
                largestItemQuantity = largest?.quantity,
                itemsByTerminal = producerEdges
                    .groupBy { it.fromNodeId }
                    .mapValues { (_, edges) -> edges.sumOf { it.quantity ?: 0L } },
            )
        }
}

/**
 * The concentration warning on the by-hand node — "Oak Log + Ice = 84%".
 *
 * Hand gathering is almost always dominated by two or three materials (on the YAMS import,
 * four of ninety-four are 98% of it), and that concentration is the actionable fact: it is
 * what a tree farm or an ice farm would remove. Null when nothing dominates.
 */
fun concentrationOf(top: List<Pair<String, Long>>, total: Long): String? {
    if (total <= 0 || top.isEmpty()) return null
    val leading = top.take(2)
    val share = (leading.sumOf { it.second } * 100) / total
    if (share < 50) return null
    return "${leading.joinToString(" + ") { shortItemName(it.first) }} = $share%"
}

/**
 * The by-hand node, speaking for every drawn goal at once (MCO-563).
 *
 * Items add across projects: each one's hand list is separate work. Materials do not — a
 * material two projects both need is one thing to go and gather, so it is counted once, and
 * the concentration warning ranks materials by their combined quantity. Null when nothing is
 * left to gather by hand.
 */
fun handGatheredOf(byTerminal: Map<Int, List<HandMaterial>>): RoadmapGraphLayout.HandGathered? {
    val rows = byTerminal.values.flatten()
    val total = rows.sumOf { it.quantity }
    if (total <= 0) return null

    val largest = rows
        .groupBy { it.itemId }
        .map { (_, same) -> same.first().name to same.sumOf { it.quantity } }
        .sortedByDescending { it.second }
        .take(2)

    return RoadmapGraphLayout.HandGathered(
        items = total,
        materials = rows.distinctBy { it.itemId }.size,
        concentration = concentrationOf(largest, total),
        itemsByTerminal = byTerminal
            .mapValues { (_, materials) -> materials.sumOf { it.quantity } }
            .filterValues { it > 0 },
    )
}

/**
 * "Oak Log (Block)" → "Oak Log".
 *
 * The `(Block)` / `(Item)` suffix is the app's display convention everywhere else, but this
 * line has 216px and one line to work with — with the suffixes the warning wraps to two lines
 * and is clipped by the node it sits in. The disambiguation earns nothing here: nobody reads
 * "Oak Log + Ice = 84%" and wonders which kind of ice.
 */
internal fun shortItemName(name: String): String =
    name.removeSuffix(" (Block)").removeSuffix(" (Item)")
