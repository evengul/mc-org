package app.mcorg.pipeline.world.roadmap

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.domain.model.world.RoadmapNode
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.world.roadmap.RoadmapGraphLayout.format

/**
 * The farms still to build, as a **set** rather than a queue (MCO-571, design frames 4B and 4C).
 *
 * Once a world has farms producing, nothing upstream of its goals is usually waiting on
 * anything else: the six unbuilt farms of a mature world each feed a build directly, and drawing
 * them as a left-to-right band asserted an order that did not exist. They leave the graph and
 * become a table — sorted by state, then name, because without calibrated prices (MCO-564) there
 * is no honest way to rank them by what they save.
 *
 * **Order survives only where an edge says so.** Two unbuilt farms with an edge between them do
 * have an order, and that chain alone comes back as a band above the graph (4C). A partial order
 * is not a numbering, so the table never gets a `#` column: it indents a chained farm under the
 * one it waits on instead.
 *
 * **An unanswered loop is not an order.** [RoadmapCycles] sets one edge of a balanced loop aside
 * so the page can render, and that guess leaves a perfectly drawable chain behind. Drawing it
 * would answer the question the page is asking above the card, so the farms in an unanswered
 * loop read `⚠ order unsettled` instead, and nothing between them is indented or banded.
 *
 * Pure, like [RoadmapGraphLayout]: one derivation over the [Roadmap]'s own edges, so the table,
 * the band and the graph's upcoming-supply ropes cannot disagree about which farms are in play.
 */
object RoadmapToBuild {

    // ---- outputs -------------------------------------------------------------------------

    /** One settled thing a farm waits on: another farm still to build. */
    data class Wait(val projectId: Int, val name: String, val itemName: String?, val quantity: Long?)

    data class Row(
        val projectId: Int,
        val name: String,
        val state: ProjectState,
        /**
         * Whether anything has been collected for it or any of its tasks done. "Building" is read
         * from this rather than from [state]: a project's state is set by the door it came in
         * through, and every import arrives ACTIVE whether or not anyone has touched it (MCO-579).
         */
        val started: Boolean,
        /** What it feeds: the goals, in panel order, or the farms when it feeds none. */
        val supplies: List<String>,
        /** Sum of the supply lines to [supplies]. Mixes crafted and raw items — see the table's note. */
        val items: Long,
        /** The one material, when the farm sends exactly one — "85 Prismarine Shard" says more than "85". */
        val singleItem: String?,
        /** Indentation: 0 for a farm that waits on nothing still to build. */
        val depth: Int,
        /** Everything it waits on, the claims an earlier farm already covers included. */
        val waitsOn: List<Wait>,
        /** In a loop nobody has answered yet, so it has no order to show. */
        val unsettled: Boolean,
        /** Its place in a total order — 1 to n — or null when the farms to build have none. */
        val step: Int? = null,
    ) {
        /** "◐ building", "‖ paused" or "○ planned", from what has been done rather than declared. */
        val label: String get() = progressLabel(state, started)
    }

    /**
     * The farms still to build, and the order among them.
     *
     * [rows] is in table order. [upcomingByTerminal] is what all of them together send each final
     * project — the one dashed rope per panel from the graph's upcoming-supply tab.
     */
    data class ToBuild(
        val rows: List<Row>,
        val upcomingByTerminal: Map<Int, Long>,
        /** Farms with an edge to or from another farm still to build. */
        val ordered: Set<Int>,
        /** How many of [rows] feed each goal directly, by project id — "16 of the 22 feed it". */
        val feedersByTerminal: Map<Int, Int> = emptyMap(),
        /**
         * Every ordered farm, in order, when they form a single line (frame 5B): each has at most one
         * farm immediately before it and one after. A total order is a numbering, so the page lists
         * it with a `#` instead of drawing columns. Null for a partial order or none at all.
         */
        val chain: List<Row>? = null,
    ) {
        /** Started and not paused — what FINISH THESE FIRST names. */
        val inProgress: List<Row> get() = rows.filter { it.started && it.state != ProjectState.PAUSED }
        val unsettled: Int get() = rows.count { it.unsettled }
        val totalItems: Long get() = rows.sumOf { it.items }
        val isEmpty: Boolean get() = rows.isEmpty()
    }

    // ---- the derivation ------------------------------------------------------------------

    /**
     * Every unfinished project upstream of [terminals], as the TO BUILD table, plus the order among
     * them: a band of columns for a partial order, a numbered [ToBuild.chain] for a total one.
     *
     * Upstream of *any* goal rather than only the drawn ones: a farm feeding the fourth
     * goal is still work, and would otherwise appear in no section of the page.
     *
     * @param started projects with anything collected or any task done — see [Row.started].
     */
    fun of(roadmap: Roadmap, terminals: List<RoadmapNode>, started: Set<Int> = emptySet()): ToBuild {
        val farms = RoadmapGraphLayout.unbuiltUpstreamOf(roadmap, terminals)
        val farmIds = farms.mapTo(mutableSetOf()) { it.projectId }
        val terminalIds = terminals.map { it.projectId }
        val byId = roadmap.nodes.associateBy { it.projectId }

        // Members of each unanswered loop, by loop. An edge between two farms of the same loop is
        // what the guess left behind, not an order anybody stated.
        val loops = roadmap.cycles.map { it.projectIds.toSet() }
        val unsettledIds = loops.flatMapTo(mutableSetOf()) { it }.intersect(farmIds)
        fun sameLoop(a: Int, b: Int) = loops.any { a in it && b in it }

        // One edge per ordered pair between farms still to build, the largest claim standing for
        // it — a farm needing three things from another is one thing to wait for. Blocking only: an
        // unbuilt farm whose output a running farm already covers (MCO-466) is not something to wait on.
        val orderEdges = roadmap.edges
            .filter { it.fromNodeId in farmIds && it.toNodeId in farmIds && it.fromNodeId != it.toNodeId }
            .filter { it.isBlocking }
            .filterNot { sameLoop(it.fromNodeId, it.toNodeId) }
            .groupBy { it.fromNodeId to it.toNodeId }
            .map { (_, same) -> same.maxBy { it.quantity ?: -1L } }

        val waitsOn = orderEdges.groupBy({ it.fromNodeId }) { edge ->
            Wait(edge.toNodeId, edge.toNodeName, edge.itemName, edge.quantity)
        }
        val ordered = orderEdges.flatMapTo(mutableSetOf()) { listOf(it.fromNodeId, it.toNodeId) }

        // The order's skeleton: a wait only where no longer path already says it. A tree farm that
        // waits on all five farms before it is, as an order, one step after the last of them —
        // drawn as five arrows it is a fan of crossing lines labelled with the wrong farms.
        val immediateBefore = transitiveReduction(orderEdges.map { it.fromNodeId to it.toNodeId })
        // An unanswered loop leaves the order open: a farm in it may come before the chain's first,
        // so numbering the rest would claim a total order the user has not given.
        val chainIds = if (unsettledIds.isEmpty()) totalOrderOf(ordered, immediateBefore) else null
        val orderDepth = depthsOf(ordered, immediateBefore)

        val sortKey = compareBy<RoadmapNode>(
            { progressRank(it.state, it.projectId in started) },
            { it.projectName.lowercase() },
            { it.projectId },
        )

        val supplies = farms.associate { it.projectId to suppliesOf(roadmap, it, terminalIds, farmIds) }
        val rows = mutableListOf<Row>()
        val placed = mutableSetOf<Int>()
        fun row(farm: RoadmapNode, depth: Int, step: Int?): Row {
            val supply = supplies.getValue(farm.projectId)
            return Row(
                projectId = farm.projectId,
                name = farm.projectName,
                state = farm.state,
                started = farm.projectId in started,
                supplies = supply.names,
                items = supply.items,
                singleItem = supply.singleItem,
                depth = depth,
                // Nearest first: the farm right before it leads, the ones further up follow in turn.
                waitsOn = waitsOn[farm.projectId].orEmpty().sortedWith(
                    compareByDescending<Wait> { orderDepth[it.projectId] ?: 0 }.thenBy { it.name.lowercase() }
                ),
                unsettled = farm.projectId in unsettledIds,
                step = step,
            )
        }

        if (chainIds != null) {
            // A total order: the line first, numbered, then everything nothing orders.
            chainIds.forEachIndexed { index, id ->
                placed += id
                rows += row(byId.getValue(id), depth = 0, step = index + 1)
            }
            farms.filter { it.projectId !in placed }.sortedWith(sortKey).forEach { rows += row(it, 0, null) }
        } else {
            // A partial order, or none: state then name, a chained farm under the farm immediately
            // before it.
            val parentOf = farms.associate { farm ->
                farm.projectId to immediateBefore[farm.projectId].orEmpty()
                    .mapNotNull { byId[it] }
                    .minWithOrNull(sortKey)
                    ?.projectId
            }
            val childrenOf = farms
                .filter { parentOf[it.projectId] != null }
                .groupBy { parentOf.getValue(it.projectId)!! }
                .mapValues { (_, children) -> children.sortedWith(sortKey) }
            fun place(farm: RoadmapNode, depth: Int) {
                if (!placed.add(farm.projectId)) return
                rows += row(farm, depth, null)
                childrenOf[farm.projectId].orEmpty().forEach { place(it, depth + 1) }
            }
            farms.filter { parentOf[it.projectId] == null }.sortedWith(sortKey).forEach { place(it, 0) }
            // A floor, never the path: the edges are acyclic once loops are broken, so every farm has
            // a root above it. Should one ever survive, it is listed flat rather than lost.
            farms.filter { it.projectId !in placed }.sortedWith(sortKey).forEach { place(it, 0) }
        }

        // --- upcoming supply, per goal ---------------------------------------------
        val upcoming = roadmap.edges
            .filter { it.toNodeId in farmIds && it.fromNodeId in terminalIds }
            .groupBy { it.fromNodeId }
            .mapValues { (_, edges) -> edges.sumOf { it.quantity ?: 0L } }
            .filterValues { it > 0 }

        return ToBuild(
            rows = rows,
            upcomingByTerminal = upcoming,
            ordered = ordered,
            feedersByTerminal = roadmap.edges
                .filter { it.toNodeId in farmIds && it.fromNodeId in terminalIds }
                .groupBy { it.fromNodeId }
                .mapValues { (_, edges) -> edges.map { it.toNodeId }.distinct().size },
            chain = chainIds?.map { id -> rows.first { it.projectId == id } },
        )
    }

    /**
     * Each waiting farm's *immediate* predecessors: `waiter → [farms right before it]`.
     *
     * [waits] are `(waiter, waited on)` pairs over an acyclic set. A pair is dropped when another
     * farm the waiter waits on already comes after the one it names — the longer path says it.
     */
    internal fun transitiveReduction(waits: List<Pair<Int, Int>>): Map<Int, List<Int>> {
        val before = waits.groupBy({ it.first }, { it.second })
        val ancestors = mutableMapOf<Int, Set<Int>>()
        fun ancestorsOf(node: Int, visiting: MutableSet<Int> = mutableSetOf()): Set<Int> {
            ancestors[node]?.let { return it }
            // A loop cannot survive RoadmapCycles; should one, it is cut here rather than recursed.
            if (!visiting.add(node)) return emptySet()
            val result = before[node].orEmpty().flatMapTo(mutableSetOf()) { listOf(it) + ancestorsOf(it, visiting) }
            ancestors[node] = result
            return result
        }
        return before.mapValues { (waiter, direct) ->
            direct.filter { candidate ->
                direct.none { other -> other != candidate && candidate in ancestorsOf(other) }
            }.distinct()
        }.filterValues { it.isNotEmpty() }
    }

    /**
     * Each farm's longest path from a farm that waits on nothing — Kahn's order over an acyclic
     * graph. A farm a surviving loop leaves unplaced sits at 0 rather than being lost.
     */
    internal fun depthsOf(ids: Collection<Int>, immediateBefore: Map<Int, List<Int>>): Map<Int, Int> {
        val before = ids.associateWith { id -> immediateBefore[id].orEmpty().filter { it in ids } }
        val depth = mutableMapOf<Int, Int>()
        var pending = ids.toList()
        while (pending.isNotEmpty()) {
            val ready = pending.filter { id -> before.getValue(id).all { it in depth } }
            if (ready.isEmpty()) break
            ready.forEach { id -> depth[id] = (before.getValue(id).maxOfOrNull { depth.getValue(it) + 1 } ?: 0) }
            pending = pending - ready.toSet()
        }
        pending.forEach { depth[it] = 0 }
        return depth
    }

    /**
     * [ordered] as one line, first to last, or null when the order is not total: some farm has two
     * farms immediately before or after it, or the farms make more than one chain.
     */
    internal fun totalOrderOf(ordered: Set<Int>, immediateBefore: Map<Int, List<Int>>): List<Int>? {
        if (ordered.size < 2) return null
        if (immediateBefore.values.any { it.size > 1 }) return null
        val after = immediateBefore.entries.flatMap { (waiter, before) -> before.map { it to waiter } }
            .groupBy({ it.first }, { it.second })
        if (after.values.any { it.size > 1 }) return null
        val roots = ordered.filter { immediateBefore[it].isNullOrEmpty() }
        if (roots.size != 1) return null
        val line = generateSequence(roots.single()) { after[it]?.singleOrNull() }.toList()
        return line.takeIf { it.size == ordered.size }
    }

    private data class Supply(val names: List<String>, val items: Long, val singleItem: String?)

    /**
     * What [farm] feeds, for the SUPPLIES and ITEMS SUPPLIED columns.
     *
     * The goals it feeds, in panel order — that is what the table is about. A farm that
     * feeds none of them directly is in the set because it feeds another farm still to build, and
     * says so, rather than reading "nothing".
     */
    private fun suppliesOf(roadmap: Roadmap, farm: RoadmapNode, terminalIds: List<Int>, farmIds: Set<Int>): Supply {
        val out = roadmap.edges.filter { it.toNodeId == farm.projectId }
        val toFinal = out.filter { it.fromNodeId in terminalIds }
        val lines = toFinal.ifEmpty { out.filter { it.fromNodeId in farmIds } }
        val names = if (toFinal.isNotEmpty()) {
            terminalIds.mapNotNull { id -> toFinal.firstOrNull { it.fromNodeId == id }?.fromNodeName }
        } else {
            lines.map { it.fromNodeName }.distinct().sortedBy { it.lowercase() }
        }
        val items = lines.mapNotNull { it.itemName }.distinct()
        return Supply(
            names = names,
            items = lines.sumOf { it.quantity ?: 0L },
            singleItem = items.singleOrNull(),
        )
    }

    /**
     * Building first, then paused, then planned: finishing what is open needs no prices. "Building"
     * is a started project, not an ACTIVE one — see [Row.started].
     */
    internal fun progressRank(state: ProjectState, started: Boolean): Int = when {
        state == ProjectState.PAUSED -> 1
        started -> 0
        else -> 2
    }

    /** "◐ building", "‖ paused", "○ planned" — a glyph beside every word, never colour alone. */
    fun progressLabel(state: ProjectState, started: Boolean): String = when {
        state == ProjectState.PAUSED -> "‖ paused"
        started -> "◐ building"
        else -> "○ planned"
    }

    /**
     * A goal's state as a short label, for the list of those past the panels: building or
     * planned by [progressLabel]'s rule, like every farm, and any other state by its name.
     */
    fun stateLabel(state: ProjectState, started: Boolean): String = when (state) {
        ProjectState.ACTIVE, ProjectState.PENDING, ProjectState.PAUSED -> progressLabel(state, started)
        else -> state.name.lowercase()
    }

    /** "Storage System YAMS only", "Storage System YAMS + Copper Library". */
    fun suppliesText(names: List<String>): String = when (names.size) {
        0 -> "nothing"
        1 -> "${names.single()} only"
        else -> names.joinToString(" + ")
    }

    /**
     * "51,092", or "4 sb Prismarine Shard" when the farm sends one material: one item is a figure in
     * the boxes a player fills (MCO-707), a sum of several is a plain count.
     */
    fun itemsText(row: Row, stacks: StackSizes = StackSizes.UNKNOWN): String =
        row.singleItem?.let { "${RoadmapGraphLayout.quantityText(row.items, it, stacks)} ${shortItemName(it)}" }
            ?: format(row.items)

    /** "for 3,787 Cobblestone" - what a farm waits for, under the farm's name; null for a hand-made ordering. */
    fun waitLine(wait: Wait, stacks: StackSizes = StackSizes.UNKNOWN): String? = wait.itemName?.let { item ->
        val amount = wait.quantity?.let { "${RoadmapGraphLayout.quantityText(it, item, stacks)} " } ?: ""
        "for $amount${shortItemName(item)}"
    }

    // ---- grouping by destination (frame 5A) ------------------------------------------------

    /** One run of the TO BUILD table, named for where its farms' output goes. */
    data class Group(val supplies: List<String>, val rows: List<Row>)

    /**
     * The table grouped by what each farm feeds, or null when state still separates the rows.
     *
     * A fresh world's farms are all planned, so "state, then name" collapses into "name" and the
     * table stops saying anything. Grouping by destination puts the one fact that does differ up
     * front — and uses the supply column's groups, so a farm that goes DONE lands in the group it
     * was already listed under.
     *
     * Only when nothing is ordered either: a chained farm sits under the farm it waits on (4C), and
     * a group heading would cut it away from its parent.
     *
     * Ordered as 5A draws it: the farms feeding the most goals first, then one group per
     * goal in panel order, then farms that feed only other farms. [emptyFinals] are the
     * drawn goals no farm feeds alone — stated, not omitted, as the supply column does.
     */
    fun groupsOf(toBuild: ToBuild, drawn: List<RoadmapNode>): Grouped? {
        if (toBuild.rows.isEmpty() || toBuild.ordered.isNotEmpty()) return null
        if (toBuild.rows.map { it.label }.distinct().size > 1) return null

        val panelOrder = drawn.map { it.projectName }
        val groups = toBuild.rows
            .groupBy { it.supplies }
            .map { (supplies, rows) -> Group(supplies, rows.sortedBy { it.name.lowercase() }) }
            .sortedWith(
                compareByDescending<Group> { it.supplies.size }
                    .thenBy { group -> group.supplies.firstOrNull()?.let { panelOrder.indexOf(it) }?.takeIf { it >= 0 } ?: Int.MAX_VALUE }
                    .thenBy { it.supplies.joinToString() }
            )
        val alone = groups.filter { it.supplies.size == 1 }.mapTo(mutableSetOf()) { it.supplies.single() }
        return Grouped(
            // "planned", "building", "paused" — the label without its glyph, for "ALL PLANNED".
            stateWord = toBuild.rows.first().label.substringAfter(' '),
            groups = groups,
            emptyFinals = panelOrder.filter { it !in alone },
        )
    }

    data class Grouped(val stateWord: String, val groups: List<Group>, val emptyFinals: List<String>)

    // ---- copy -----------------------------------------------------------------------------

    /**
     * The one line under TO BUILD's label, about the order among the farms. Plain sentences, no
     * colon joints. [goals] is how many goals the world has, for "before the three goals".
     */
    fun orderLine(toBuild: ToBuild, goals: Int): String {
        val total = toBuild.rows.size
        val chain = toBuild.chain
        return when {
            toBuild.unsettled > 0 -> "Which farm comes first is not settled yet, so none of them has an order."
            chain != null && chain.size == total -> "Build them in this order" + beforeGoals(goals) + "."
            chain != null -> "Build the first ${countWord(chain.size)} in this order" + beforeGoals(goals) +
                ". The other ${countWord(total - chain.size)} can be built in any order."
            toBuild.ordered.isNotEmpty() && toBuild.ordered.size == total ->
                "Each farm is indented below the farms it waits on."
            toBuild.ordered.isNotEmpty() ->
                "A farm that waits is indented below the farms it waits on. The other ${countWord(total - toBuild.ordered.size)} " +
                    "can be built in any order."
            total == 1 -> "It waits on nothing."
            else -> "They can be built in any order."
        }
    }

    private fun beforeGoals(goals: Int): String = when (goals) {
        0 -> ""
        1 -> ", before the goal"
        else -> ", before the ${countWord(goals)} goals"
    }

    /** "six" for counts a reader takes in at a glance, digits past twelve. */
    fun countWord(n: Int): String = listOf(
        "none", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    ).getOrElse(n) { n.toString() }
}
