package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.label
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.emptyNote
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.domain.model.world.ManualOrdering
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.domain.model.world.RoadmapNode
import app.mcorg.pipeline.world.roadmap.GatherProgress
import app.mcorg.pipeline.world.roadmap.gatheredText
import app.mcorg.pipeline.world.roadmap.RoadmapGraphLayout
import app.mcorg.pipeline.world.roadmap.RoadmapGraphLayout.Graph
import app.mcorg.pipeline.world.roadmap.RoadmapGraphLayout.GraphNode
import app.mcorg.pipeline.world.roadmap.RoadmapGraphLayout.NodeKind
import app.mcorg.pipeline.world.roadmap.RoadmapGraphLayout.Tone
import app.mcorg.pipeline.world.roadmap.RoadmapToBuild
import app.mcorg.pipeline.world.roadmap.HandListSplit
import app.mcorg.pipeline.world.roadmap.StoppedFarm
import app.mcorg.presentation.templated.dsl.BadgeStatus
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.badge
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.progressBar
import app.mcorg.presentation.templated.dsl.statusBadge
import app.mcorg.presentation.templated.dsl.WorldTab
import app.mcorg.presentation.templated.dsl.worldBar
import app.mcorg.presentation.templated.dsl.newProjectMenu
import app.mcorg.presentation.templated.dsl.pageHeading
import kotlinx.html.ButtonType
import kotlinx.html.DIV
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.SPAN
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.summary

/**
 * Everything the graph view renders, assembled by the handler so the template stays pure.
 *
 * [graph] is null where the world has no chain to draw — a world whose projects share no
 * edges. The page then keeps its list sections and says so, rather than drawing an empty panel.
 */
data class RoadmapGraphView(
    val roadmap: Roadmap,
    val graph: Graph?,
    /** The farms still to build, as a set (MCO-571). Empty when everything upstream is built. */
    val toBuild: RoadmapToBuild.ToBuild,
    /**
     * Whether any finished farm feeds a drawn final project. Without one there is no supply column,
     * and the panels are drawn as a row with no graph around them (MCO-544, frame 5A).
     */
    val producing: Boolean = true,
    val producerCount: Int,
    /** Every project in the world, shelved ones included - the heading's "12 projects". */
    val projectCount: Int = 0,
    /** The world's Minecraft version, for the heading's "Minecraft 1.21.4". Null when it could not be read. */
    val minecraftVersion: String? = null,
    /** Every final project in the world, drawn or past the cap — "3, none first". */
    val finalProjectCount: Int = 0,
    /** What is left by hand across the drawn panels — the graph's by-hand node, or 5A's strip. */
    val handTotals: RoadmapGraphLayout.HandGathered? = null,
    /** Final projects past the panel cap — listed under the graph, since no other view does now. */
    val hiddenTerminals: List<RoadmapNode> = emptyList(),
    /**
     * For a total order (5B): the drawn final projects' hand list with each prefix of the order
     * built, step by step. Null where it could not be measured.
     */
    val chainLeftAfter: List<Long?> = emptyList(),
    /** The drawn final projects' hand list now — the "before any of them" row. */
    val byHandNow: Long = 0,
    /** Projects with anything collected or any task done — "building" rather than "planned". */
    val started: Set<Int> = emptySet(),
    /** Gathered / required by project id, for every project that declares gathering (MCO-692). */
    val gathered: Map<Int, GatherProgress> = emptyMap(),
    /** Projects that make something — the TO BUILD rows that can be gathered instead (MCO-574). */
    val farms: Set<Int> = emptySet(),
    val producerRows: List<ProducerRow>,
    val unchained: List<UnchainedRow>,
    /** The final projects drawn as panels, largest demand first (MCO-563). */
    val terminals: List<RoadmapNode>,
    /** Each drawn final project's plan totals, by project id. */
    val terminalStats: Map<Int, RoadmapGraphLayout.TerminalStats>,
    val manualEdgeNote: String?,
    val dataGaps: List<DataGap>,
    /** Decommissioned farms and what no farm covers since they stopped — see [stoppedSection]. */
    val stopped: List<StoppedFarm> = emptyList(),
    /** The world's hand-made orderings, for § 4's roster — see [manualOrderingSection]. */
    val manualOrderings: List<ManualOrdering> = emptyList(),
    /** Edges the app derived rather than anybody typing, for the roster's "these are yours" line. */
    val generatedEdgeCount: Int = 0,
    /** Cancelled and archived projects — see [shelvedSection]. */
    val shelved: List<ShelvedRow> = emptyList(),
) {
    data class ProducerRow(val projectId: Int, val name: String, val items: Long, val edges: Int)

    data class ShelvedRow(val projectId: Int, val name: String, val state: ProjectState)

    data class UnchainedRow(val projectId: Int, val name: String, val note: String, val tone: Tone)

    /** A finished farm that declares no productions — it supplies nothing and nobody notices. */
    data class DataGap(val projectId: Int, val message: String)
}

/**
 * The world roadmap as a weighted dependency graph (MCO-469).
 *
 * Replaces the flat table as the default view — the table survives behind the view switch,
 * unchanged, because it is still the form that survives hundreds of rows and a screen reader.
 *
 * The design's whole claim is that **sequence and supply are different questions**. The work —
 * what to finish, the order that really exists among the farms still to build, and every one of
 * them — comes first; the graph below it is supply only, finished farms feeding the final
 * projects. Nothing unbuilt enters the graph's column. See [RoadmapGraphLayout] for its geometry.
 *
 * One page whatever state the world is in (MCO-544): a world with nothing producing has the same
 * sections in the same order, and only the graph changes — no column, the panels as a row (5A).
 */
fun roadmapGraphPage(
    user: TokenProfile,
    view: RoadmapGraphView,
    isWorldAdmin: Boolean = false,
): String = pageShell(
    pageTitle = "${view.roadmap.worldName} roadmap",
    user = user,
) {
    appHeader(
        worldName = view.roadmap.worldName,
        worldId = view.roadmap.worldId,
        user = user,
        // The breadcrumb locates the *world*; which section of it you are in is the tab
        // bar's job (MCO-474).
        breadcrumbBlock = {
            link("Worlds", "/worlds").current(view.roadmap.worldName)
        }
    )
    main {
        container {
            worldBar(view.roadmap.worldId, WorldTab.ROADMAP, isWorldAdmin)
            // The title sits outside the card, as on every other page
            // (MCO-505). It heads an empty world too. "+ New project" is the heading's action
            // (MCO-725); creating a project is admin-only (MCO-626), so a member gets neither the
            // menu nor the dialogs its doors open, which travel together.
            pageHeading("Roadmap", headerMeta(view), actions = {
                if (isWorldAdmin && !view.roadmap.isEmpty()) newProjectMenu(view.roadmap.worldId)
            })
            if (isWorldAdmin) newProjectDialogs(view.roadmap.worldId)
            if (view.roadmap.isEmpty()) {
                // This is the view a world opens on, so it is the first thing a new world
                // shows — and it used to be an empty card with four empty sections in it.
                // The world's one empty state answers it instead (see [worldEmptyState]).
                worldEmptyState(view.roadmap.worldId, canCreate = isWorldAdmin)
            } else {
                // Above the card: a loop makes any order on the page an assumption, so the page
                // asks before it draws. It used to draw the assumed order as settled and leave the
                // question to the old table view alone.
                cycleSection(view.roadmap, canEdit = isWorldAdmin)
                div("rmg-card") {
                    id = "roadmap-graph"
                    // The work, then the picture of it (MCO-725): one list of the farms still to
                    // build, in the order that really exists among them, and then the graph, whose
                    // promised-supply tab links back up to it.
                    view.toBuild.takeIf { !it.isEmpty }?.let { toBuild ->
                        toBuildSection(view, toBuild, canEdit = isWorldAdmin)
                    }
                    // Outside the TO BUILD block: with every farm gathered instead there is nothing left
                    // to build, and this is then the only place the undo lives.
                    gatheringInsteadSection(view, canEdit = isWorldAdmin)
                    graphSection(view)
                    moreFinalProjectsSection(view)
                    // Between the graph and the lists, as the design orders it: the graph is
                    // where you *see* that one hand-made edge sets the world's depth, and this
                    // is where you do something about it (MCO-302).
                    manualOrderingSection(
                        worldId = view.roadmap.worldId,
                        orderings = view.manualOrderings,
                        settledLoops = view.roadmap.resolvedOrders,
                        generatedEdgeCount = view.generatedEdgeCount,
                        projectCount = view.roadmap.nodes.size,
                        canEdit = isWorldAdmin,
                    )
                    unchainedSection(view)
                    producingSection(view)
                    stoppedSection(view)
                    shelvedSection(view)
                }
            }
        }
    }
}

/**
 * "12 projects · Minecraft 1.21.4" (MCO-725): what the world holds, not a tally of the sections
 * below, which each carry their own count. An empty world says "0 projects" and nothing else.
 */
private fun headerMeta(view: RoadmapGraphView): String = buildList {
    add("${view.projectCount} ${if (view.projectCount == 1) "project" else "projects"}")
    if (!view.roadmap.isEmpty()) view.minecraftVersion?.let { add("Minecraft $it") }
}.joinToString(" · ")

// ---- 2. TO BUILD (MCO-725) ---------------------------------------------------------------

/**
 * TO BUILD: every farm still to build that feeds a goal, as the one list of the page's top half.
 *
 * It replaced three panels that showed the same farms (START HERE, the order panel and this table):
 * the order among the farms is a column here ("Waits on", with the shared item under the name), and
 * a total order is a numbering with the hand list left after each step beside it. Where the order
 * is partial a chained farm is indented under the one it waits on, as before.
 *
 * No hours: prices are only relatively calibrated (MCO-564), and the board's hours column is
 * MCO-573's. "Gather instead" is on every row for a world admin (MCO-574), an action rather than a
 * recommendation, so it needs no price.
 */
private fun FlowContent.toBuildSection(view: RoadmapGraphView, toBuild: RoadmapToBuild.ToBuild, canEdit: Boolean) {
    val count = toBuild.rows.size
    val grouped = RoadmapToBuild.groupsOf(toBuild, view.terminals)
    div("rmg-section rmg-tobuild") {
        id = "roadmap-to-build"
        if (grouped != null) {
            groupedToBuild(view, toBuild, grouped, canEdit)
            return@div
        }
        val chain = toBuild.chain != null
        val f = RoadmapGraphLayout::format
        div("rmg-tobuild__head") {
            sectionHeading { +"TO BUILD $count" }
        }
        p("rmg-tobuild__order") { +RoadmapToBuild.orderLine(toBuild, view.finalProjectCount) }
        val tableClasses = buildString {
            append("rmg-tobuild__table")
            if (chain) append(" rmg-tobuild__table--chain")
            if (canEdit) append(" rmg-tobuild__table--actions")
        }
        ariaTable(tableClasses, "Farms to build") {
            ariaRow("rmg-tobuild__row rmg-tobuild__row--head") {
                if (chain) ariaCell(header = true) { +"#" }
                ariaCell(header = true) { +"Farm" }
                ariaCell(header = true) { +"State" }
                ariaCell(header = true) { +"Waits on" }
                ariaCell(header = true) { +"Supplies" }
                ariaCell("rmg-tobuild__num", header = true) { +"Items supplied" }
                if (chain) ariaCell("rmg-tobuild__num", header = true) { +"Hand list after" }
                if (canEdit) ariaCell(header = true) { span("visually-hidden") { +"Action" } }
            }
            if (chain) {
                // The hand list with nothing built, which every step below it is read against.
                ariaRow("rmg-tobuild__row rmg-tobuild__row--before") {
                    ariaCell {}
                    ariaCell("rmg-tone-muted") { +"Before any of them" }
                    repeat(4) { ariaCell {} }
                    ariaCell("rmg-tobuild__num") { +f(view.byHandNow) }
                    if (canEdit) ariaCell {}
                }
            }
            toBuild.rows.forEachIndexed { index, row ->
                val band = if (index % 2 == 1) " rmg-tobuild__row--band" else ""
                val start = if (chain && row.step == 1) " rmg-tobuild__row--start" else ""
                val depth = row.depth.coerceAtMost(3)
                ariaRow("rmg-tobuild__row$band$start") {
                    if (chain) ariaCell("rmg-tone-muted rmg-tobuild__step") { row.step?.let { +"$it" } }
                    ariaCell("rmg-tobuild__name rmg-tobuild__name--depth-$depth") {
                        if (chain && row.step == 1) div("rmg-tobuild__start-label") { +"Start here" }
                        a(classes = "rmg-tobuild__link") {
                            href = "/worlds/${view.roadmap.worldId}/projects/${row.projectId}"
                            +row.name
                        }
                    }
                    ariaCell("rmg-tone-muted") {
                        +row.label
                        // How far along, as the Projects tab showed it (MCO-692). Only once something
                        // is gathered: "0 / 5,000" on every planned row says nothing "planned" does not.
                        view.gathered[row.projectId]?.takeIf { it.collected > 0 }?.let {
                            div("rmg-tobuild__gathered") { +gatheredText(it) }
                        }
                    }
                    ariaCell("rmg-tobuild__waits") { waitsCell(row) }
                    ariaCell("rmg-tone-muted") { +RoadmapToBuild.suppliesText(row.supplies) }
                    ariaCell("rmg-tobuild__num${if (row.singleItem != null) " rmg-tobuild__num--named" else ""}") {
                        +RoadmapToBuild.itemsText(row)
                    }
                    if (chain) {
                        ariaCell("rmg-tobuild__num") {
                            row.step?.let { +(view.chainLeftAfter.getOrNull(it - 1)?.let(f) ?: "unknown") }
                        }
                    }
                    if (canEdit) ariaCell("rmg-tobuild__action") { if (row.projectId in view.farms) gatherInsteadForm(view.roadmap.worldId, row) }
                }
            }
            // A total of one row is that row again.
            if (count > 1) {
                ariaRow("rmg-tobuild__row rmg-tobuild__row--total") {
                    if (chain) ariaCell {}
                    ariaCell { +if (count == 2) "both" else "all ${RoadmapToBuild.countWord(count)}" }
                    repeat(3) { ariaCell {} }
                    ariaCell("rmg-tobuild__num") { +f(toBuild.totalItems) }
                    if (chain) ariaCell {}
                    if (canEdit) ariaCell {}
                }
            }
        }
        itemsCaveat()
    }
}

/**
 * The "Waits on" cell: each farm the row waits on, the shared item under its name. A farm in an
 * unanswered loop says so instead, and links to the question; both are shown when both are true,
 * since a farm in a loop can still wait on a farm outside it.
 */
private fun SPAN.waitsCell(row: RoadmapToBuild.Row) {
    if (row.waitsOn.isEmpty() && !row.unsettled) {
        span("rmg-tone-muted") { +"nothing" }
        return
    }
    row.waitsOn.forEach { wait ->
        div("rmg-tobuild__wait") {
            span { +wait.name }
            RoadmapToBuild.waitLine(wait)?.let { line -> div("rmg-tone-muted rmg-tobuild__wait-item") { +line } }
        }
    }
    if (row.unsettled) {
        a(classes = "rmg-tone-amber rmg-tobuild__unsettled") {
            href = "#roadmap-cycles"
            +"Order unsettled"
        }
    }
}

private fun FlowContent.gatherInsteadForm(worldId: Int, row: RoadmapToBuild.Row) = projectActionForm(
    classes = "rmg-tobuild__gather",
    action = "/worlds/$worldId/roadmap/gather-instead",
    projectId = row.projectId,
    text = "gather instead",
    label = "Gather instead of building ${row.name}",
)

/**
 * A `▸` action on one project — a plain post, as the cycle answers are: the roadmap re-renders as a
 * whole. Lapis text as 4B draws it, like the page's other `▸` actions. [label] names the project,
 * since a screen reader's list of buttons would otherwise read the same words once per row.
 */
private fun FlowContent.projectActionForm(classes: String, action: String, projectId: Int, text: String, label: String) {
    form(classes = classes) {
        method = FormMethod.post
        this.action = action
        hiddenInput { name = "project"; value = projectId.toString() }
        button(classes = "rmg-act") {
            type = ButtonType.submit
            attributes["aria-label"] = label
            +"$text "
            span { attributes["aria-hidden"] = "true"; +"▸" }
        }
    }
}

/**
 * GATHERING INSTEAD — farms taken out of the plan with `gather instead ▸` (MCO-574).
 *
 * Out of TO BUILD, FINISH THESE FIRST and every count those make, but not out of sight: the farm is
 * one the world could still build, and this is where that is undone. Its items were on the hand
 * list all along; what changed is that the panels no longer count them as promised.
 */
private fun FlowContent.gatheringInsteadSection(view: RoadmapGraphView, canEdit: Boolean) {
    val farms = view.roadmap.gatheringInstead
    if (farms.isEmpty()) return
    div("rmg-section rmg-gathering") {
        id = "roadmap-gathering-instead"
        div("rmg-gathering__head") {
            sectionHeading { +"GATHERING INSTEAD · ${farms.size}" }
            span("section-note") { +"out of the plan: what they make is yours to gather, and nothing waits on them" }
        }
        div("rmg-chips") {
            farms.forEach { farm ->
                div("rmg-gathering__item") {
                    a(classes = "rmg-tobuild__link rmg-chip__name") {
                        href = "/worlds/${view.roadmap.worldId}/projects/${farm.projectId}"
                        +farm.projectName
                    }
                    span("rmg-chip__note rmg-tone-muted") {
                        +RoadmapToBuild.progressLabel(farm.state, farm.projectId in view.started)
                    }
                    if (canEdit) {
                        projectActionForm(
                            classes = "rmg-gathering__undo",
                            action = "/worlds/${view.roadmap.worldId}/roadmap/gather-instead/clear",
                            projectId = farm.projectId,
                            text = "build it after all",
                            label = "Build ${farm.projectName} after all",
                        )
                    }
                }
            }
        }
    }
}

private fun FlowContent.itemsCaveat() {
    p("rmg-tobuild__caveat") {
        span("rmg-tone-amber") { +"⚠ " }
        span("rmg-tobuild__caveat-term") { +"Items supplied" }
        +" sums supply lines, so it mixes crafted items with the raw ones underneath them. A farm's "
        +"total can count ingots that were never on the hand list. It says how much of the plan a farm "
        +"carries, not what gathering it would cost you, which is why the table is not sorted by it."
    }
}

/**
 * TO BUILD when state no longer separates anything (frame 5A): every farm planned, none ordered.
 *
 * Grouped by where each farm's output goes, then name, with no STATE column — every row would read
 * the same — and no SUPPLIES column, which the group heading now says once. The STATE column
 * returns with the first started farm, which is also when [RoadmapToBuild.groupsOf] stops grouping.
 */
private fun FlowContent.groupedToBuild(
    view: RoadmapGraphView,
    toBuild: RoadmapToBuild.ToBuild,
    grouped: RoadmapToBuild.Grouped,
    canEdit: Boolean,
) {
    val columns = if (canEdit) 3 else 2
    val count = toBuild.rows.size
    div("rmg-tobuild__head") {
        sectionHeading { +"TO BUILD $count" }
    }
    p("rmg-tobuild__order") {
        +"All ${grouped.stateWord}. ${RoadmapToBuild.orderLine(toBuild, view.finalProjectCount)}"
    }
    val classes = "rmg-tobuild__table rmg-tobuild__table--grouped${if (canEdit) " rmg-tobuild__table--actions" else ""}"
    ariaTable(classes, "Farms to build, by what they feed") {
        ariaRow("rmg-tobuild__row rmg-tobuild__row--head") {
            ariaCell(header = true) { +"FARM" }
            ariaCell("rmg-tobuild__num", header = true) { +"ITEMS SUPPLIED" }
            if (canEdit) ariaCell(header = true) { span("visually-hidden") { +"Action" } }
        }
        grouped.groups.forEach { group ->
            ariaRow("rmg-tobuild__group") {
                ariaCell(span = columns, rowHeader = true) {
                    +"FEEDS ${RoadmapToBuild.suppliesText(group.supplies).uppercase()} · ${group.rows.size}"
                }
            }
            group.rows.forEachIndexed { index, row ->
                val band = if (index % 2 == 1) " rmg-tobuild__row--band" else ""
                ariaRow("rmg-tobuild__row$band") {
                    ariaCell("rmg-tobuild__name") {
                        a(classes = "rmg-tobuild__link") {
                            href = "/worlds/${view.roadmap.worldId}/projects/${row.projectId}"
                            +row.name
                        }
                    }
                    ariaCell("rmg-tobuild__num${if (row.singleItem != null) " rmg-tobuild__num--named" else ""}") {
                        +RoadmapToBuild.itemsText(row)
                    }
                    if (canEdit) ariaCell("rmg-tobuild__action") { if (row.projectId in view.farms) gatherInsteadForm(view.roadmap.worldId, row) }
                }
                if (row.unsettled) {
                    ariaRow("rmg-tobuild__sub rmg-tobuild__sub--depth-0$band") {
                        ariaCell(span = columns) {
                            a(classes = "rmg-tone-amber rmg-tobuild__unsettled") {
                                href = "#roadmap-cycles"
                                +"Order unsettled. Which comes first is the question above"
                            }
                        }
                    }
                }
            }
        }
        // Stated rather than omitted, as the supply column states them: a final project nothing
        // here feeds on its own is a fact about the world, not a group the page forgot.
        if (grouped.emptyFinals.isNotEmpty()) {
            ariaRow("rmg-tobuild__group rmg-tobuild__group--empty") {
                ariaCell(span = columns) {
                    +grouped.emptyFinals.joinToString("  ·  ") { "FEEDS ${it.uppercase()} ONLY · none" }
                }
            }
        }
    }
    itemsCaveat()
}

// The TO BUILD table is a CSS grid of divs, so these roles are what make it a table to a screen
// reader: navigable by row and column, each cell announced with its column header. It inherited
// that job from the Table view's real <table> when that view was removed (MCO-529).

private inline fun FlowContent.ariaTable(classes: String, label: String, crossinline block: DIV.() -> Unit) =
    div(classes) {
        attributes["role"] = "table"
        attributes["aria-label"] = label
        block()
    }

private inline fun DIV.ariaRow(classes: String, crossinline block: DIV.() -> Unit) =
    div(classes) {
        attributes["role"] = "row"
        block()
    }

private inline fun DIV.ariaCell(
    classes: String? = null,
    header: Boolean = false,
    rowHeader: Boolean = false,
    span: Int = 1,
    crossinline block: SPAN.() -> Unit,
) = span(classes) {
    attributes["role"] = when {
        header -> "columnheader"
        rowHeader -> "rowheader"
        else -> "cell"
    }
    if (span > 1) attributes["aria-colspan"] = span.toString()
    block()
}

// ---- 3. the graph -----------------------------------------------------------------------

private fun FlowContent.graphSection(view: RoadmapGraphView) {
    val graph = view.graph
    // No farm produces yet, but there are final projects to report on: 5A's panel row.
    if (graph == null && view.terminals.isNotEmpty()) {
        panelRowSection(view)
        return
    }
    div("rmg-section rmg-graph") {
        if (graph == null) {
            // No legend and no line-weight key: they explain how to read a graph, and there is
            // none here. The section is its name and the one sentence (MCO-700).
            div("rmg-graph__head") {
                sectionHeading { +"SUPPLY GRAPH" }
            }
            emptyNote(
                "No project in this world supplies another yet, so there is no chain to draw. " +
                    "Define some resources and the graph fills in."
            )
            return@div
        }

        div("rmg-graph__head") {
            // Nothing in the graph is a dependency: it is supply, drawn now or promised (MCO-571),
            // and its line weight is the per-panel rank MCO-566 shipped.
            sectionHeading { +"SUPPLY GRAPH · LINE WEIGHT = RANK BY ITEMS, PER PANEL" }
            span("rmg-legend") {
                span { +"▬ SUPPLYING NOW" }
                span { +"┄ PROMISED / BY HAND" }
                span { +"▸ TAP A PROJECT TO OPEN IT" }
            }
        }

        graphPanel(view, graph)
        splitNote(view)?.let { note -> p("rmg-graph__note") { +note } }

        view.manualEdgeNote?.let { note ->
            div("callout callout--info") {
                div("callout__body") { +note }
            }
        }
    }
}

/**
 * SUPPLY · NO FARM PRODUCES YET — the graph section of a world where nothing is built (frame 5A).
 *
 * What a nothing-built world lacks is the supply column, so that is the one thing that goes: the
 * section keeps its panels and loses its left half. With no column there are no ropes and no
 * rails to draw, so the panels stand as a plain row of cards rather than absolutely-positioned
 * nodes, and each carries a bar: promised and yours either way, on one scale across the row, so
 * the bars compare panels as well as halves.
 *
 * When the first farm is done the column and its ropes appear and the panels move to the graph's
 * right edge — 5A's stated trade: keeping a 760px empty column so they never move is the near-empty
 * graph this frame replaced.
 */
private fun FlowContent.panelRowSection(view: RoadmapGraphView) {
    div("rmg-section rmg-graph") {
        div("rmg-graph__head") {
            sectionHeading { +"SUPPLY · NO FARM PRODUCES YET" }
            span("rmg-legend") {
                span("rmg-legend__key") {
                    span("rmg-swatch rmg-swatch--promised") {}
                    +"PROMISED"
                }
                span("rmg-legend__key") {
                    span("rmg-swatch rmg-swatch--yours") {}
                    +"YOURS EITHER WAY"
                }
                span { +"BAR LENGTH = BY HAND NOW, SHARED SCALE" }
            }
        }

        // The by-hand node, as a strip: there is no column to stand in, and it speaks for every
        // panel at once.
        val hand = view.handTotals
        if (hand != null) {
            div("rmg-handstrip") {
                span {
                    span("rmg-handstrip__title") {
                        +if (view.terminals.size > 1) "By hand, all ${RoadmapToBuild.countWord(view.terminals.size)}" else "By hand"
                    }
                    span("rmg-tone-muted") {
                        +" · ${RoadmapGraphLayout.format(hand.items)} items · ${hand.materials} materials"
                    }
                }
                RoadmapGraphLayout.promisedShareOf(hand)?.let { share ->
                    val farms = view.toBuild.rows.size
                    span("rmg-tone-amber") {
                        +"⚠ $share% of it is promised by the ${if (farms == 1) "farm" else "${RoadmapToBuild.countWord(farms)} farms"}"
                    }
                }
                if (!view.toBuild.isEmpty) {
                    a(classes = "rmg-handstrip__link") {
                        href = "#roadmap-to-build"
                        +"SEE TABLE ▸"
                    }
                }
            }
        }

        val scale = view.terminals.maxOfOrNull { view.terminalStats[it.projectId]?.byHand ?: 0L }?.takeIf { it > 0 }
        div("rmg-panelrow") {
            view.terminals.forEachIndexed { index, terminal ->
                val stats = view.terminalStats[terminal.projectId]
                a(classes = "rmg-panelrow__card") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${terminal.projectId}"
                    span("rmg-node__eyebrow rmg-tone-muted") {
                        +"FINAL PROJECT · ${index + 1} OF ${view.finalProjectCount}"
                    }
                    div("rmg-node__title") { +terminal.projectName }
                    if (stats != null && scale != null) handBar(stats, scale)
                    terminalBody(view, terminal.projectId)
                }
            }
            val hidden = view.finalProjectCount - view.terminals.size
            if (hidden > 0) {
                div("rmg-panelrow__card rmg-panelrow__card--more") {
                    div("rmg-node__title") { +"+$hidden more final ${if (hidden == 1) "project" else "projects"}" }
                    div("rmg-node__sub rmg-tone-muted") { +"listed below" }
                }
            }
        }
    }
}

/**
 * Promised then yours either way, as two lengths of one bar. Widths are computed per world and
 * are the only thing that reaches `style` — as [progressBar] does with its own width.
 */
private fun FlowContent.handBar(stats: RoadmapGraphLayout.TerminalStats, scale: Long) {
    val split = stats.split ?: HandListSplit.Split(promised = 0, eitherWay = stats.byHand)
    fun share(value: Long) = "%.2f".format(java.util.Locale.ROOT, value * 100.0 / scale)
    div("rmg-handbar") {
        if (split.promised > 0) {
            div("rmg-handbar__part rmg-swatch--promised") { attributes["style"] = "width: ${share(split.promised)}%" }
        }
        if (split.eitherWay > 0) {
            div("rmg-handbar__part rmg-swatch--yours") { attributes["style"] = "width: ${share(split.eitherWay)}%" }
        }
    }
}

/**
 * Under the graph, frame 4A's reading of the first panel's split — and why it will not match the
 * TO BUILD table, which is the first thing a careful reader checks.
 */
private fun splitNote(view: RoadmapGraphView): String? {
    val (terminal, split) = view.terminals.firstNotNullOfOrNull { terminal ->
        view.terminalStats[terminal.projectId]?.split?.takeIf { it.promised > 0 }?.let { terminal to it }
    } ?: return null
    val byHand = view.terminalStats.getValue(terminal.projectId).byHand
    val farms = view.toBuild.rows.size
    val built = if (farms == 1) {
        "once the farm you're building is finished"
    } else {
        "once the ${RoadmapToBuild.countWord(farms)} farms are built"
    }
    val f = RoadmapGraphLayout::format
    return "Of ${terminal.projectName}'s ${f(byHand)}-item hand list, ${f(split.promised)} disappears $built, " +
        "and ${f(split.eitherWay)} stays yours either way. Both are differences between two hand lists, so " +
        "they will not match the per-farm totals in the TO BUILD table, which count crafted items the hand " +
        "list never had, only the raw materials under them."
}

/**
 * One absolutely-positioned panel: edges underneath, nodes on top. Shared by the graph and by the
 * order band above it, which is the same vocabulary drawn about a different set of projects.
 */
private fun FlowContent.graphPanel(
    view: RoadmapGraphView,
    graph: Graph,
    /** One per panel: two SVGs on the page each defining `rmg-arrow` would duplicate an id. */
    markerId: String = "rmg-arrow",
    extra: FlowContent.() -> Unit = {},
) {
    div("rmg-panel") {
        attributes["style"] = "width: ${graph.width}px; height: ${graph.height}px"
        edgeSvg(graph, markerId)
        // Document order is promised tab → sequence → terminal → each group with its own nodes.
        // Desktop ignores it (everything is absolutely positioned); the mobile fallback drops the
        // positioning and reads exactly this order, which is the linear queue the design asks for
        // below 768px.
        graph.nodes
            .filter { it.kind == NodeKind.PROMISED }
            .forEach { node -> graphNode(view, node) }
        graph.nodes
            .filter { it.kind == NodeKind.START || it.kind == NodeKind.SEQUENCE }
            .forEach { node -> graphNode(view, node) }
        graph.nodes
            .filter { it.kind == NodeKind.TERMINAL }
            .forEach { node -> graphNode(view, node) }
        graph.groups.forEach { group ->
            groupHeader(group)
            graph.nodes
                .filter { it.group == group.key }
                .forEach { node -> graphNode(view, node) }
        }
        graph.bandCaption?.let { caption ->
            div("rmg-band-caption") {
                attributes["style"] = "left: ${caption.x}px; top: ${caption.y}px"
                +caption.text
            }
        }
        extra()
    }
}

/**
 * Edges as one inline SVG, painted *under* the HTML nodes.
 *
 * Emitted as raw markup because kotlinx.html has no SVG builders — the same route
 * [app.mcorg.presentation.templated.dsl.lucide] takes. Every interpolated value is either a
 * number this file computed or run through [escape]; nothing user-authored reaches the markup
 * unescaped.
 */
private fun FlowContent.edgeSvg(graph: Graph, markerId: String) {
    val paths = graph.edges.joinToString("\n") { edge ->
        val dash = if (edge.dashed) """ stroke-dasharray="5 4"""" else ""
        // A rope landing on an intake rail carries no arrowhead: the rail takes the one arrow
        // into the panel, which is what stopped seven of them piling up on its left edge.
        val marker = if (edge.marker) """ marker-end="url(#$markerId)"""" else ""
        val label = edge.label?.let {
            """<text x="${it.x}" y="${it.y}" class="rmg-edge__label" text-anchor="${it.anchor}">${escape(it.text)}</text>"""
        } ?: ""
        """<path d="${escape(edge.path)}" class="rmg-edge" stroke-width="${edge.strokeWidth}"$dash$marker></path>$label"""
    }

    // After the ropes, so the dots sit on top of what lands on them.
    val rails = graph.rails.joinToString("\n") { rail ->
        val line = if (rail.dots.size > 1) {
            """<path d="M ${rail.x} ${rail.top} L ${rail.x} ${rail.bottom}" class="rmg-rail"></path>"""
        } else {
            ""
        }
        val dots = rail.dots.joinToString("") {
            """<circle cx="${rail.x}" cy="$it" r="3" class="rmg-rail__dot"></circle>"""
        }
        val label =
            """<text x="${rail.x}" y="${rail.labelY}" class="rmg-rail__label" text-anchor="end">${escape(rail.label)}</text>"""
        "$line$dots$label"
    }

    consumer.onTagContentUnsafe {
        +"""
        <svg class="rmg-panel__edges" viewBox="0 0 ${graph.width} ${graph.height}" width="${graph.width}" height="${graph.height}" aria-hidden="true">
          <defs>
            <marker id="$markerId" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
              <path d="M 0 0 L 10 5 L 0 10 z" class="rmg-edge__head"></path>
            </marker>
          </defs>
          $paths
          $rails
        </svg>
        """.trimIndent()
    }
}

private fun FlowContent.groupHeader(group: RoadmapGraphLayout.GroupHeader) {
    div("rmg-group ${toneClass(group.tone)}") {
        attributes["style"] = "top: ${group.y}px"
        span("rmg-group__text") { +group.text }
        group.note?.let { span("rmg-group__note") { +it } }
    }
    div("rmg-group__rule${if (group.dashedRule) " rmg-group__rule--dashed" else ""}") {
        attributes["style"] = "top: ${group.ruleY}px"
    }
}

/**
 * One node. Position is the only thing that reaches the `style` attribute — it is computed
 * per world and cannot live in a stylesheet — following [progressBar], which does the same
 * for its width. Everything else is a class.
 */
private fun FlowContent.graphNode(view: RoadmapGraphView, node: GraphNode) {
    val geometry = buildString {
        append("left: ${node.x}px; top: ${node.y}px; width: ${node.width}px")
        if (node.height > 0) append("; height: ${node.height}px")
    }

    val body: FlowContent.() -> Unit = {
        node.eyebrow?.let { span("rmg-node__eyebrow ${toneClass(node.eyebrowTone)}") { +it } }
        div("rmg-node__title") { +node.title }
        node.subLines.forEach { line ->
            div("rmg-node__sub ${toneClass(line.tone)}") { +line.text }
        }
        // A final project's panel carries its own numbers; the "+N more" node carries none.
        if (node.kind == NodeKind.TERMINAL && node.projectId != null) terminalBody(view, node.projectId)
    }

    if (node.kind == NodeKind.PROMISED) {
        // The tab stands for the TO BUILD table, so it links there rather than to any one project.
        a(classes = "rmg-node ${kindClass(node.kind)}") {
            href = "#roadmap-to-build"
            attributes["style"] = geometry
            span("rmg-node__title") { +node.title }
            node.subLines.forEach { line -> span("rmg-node__sub ${toneClass(line.tone)}") { +line.text } }
        }
    } else if (node.projectId != null) {
        a(classes = "rmg-node ${kindClass(node.kind)}") {
            href = "/worlds/${view.roadmap.worldId}/projects/${node.projectId}"
            attributes["style"] = geometry
            body()
        }
    } else {
        div("rmg-node ${kindClass(node.kind)}") {
            attributes["style"] = geometry
            body()
        }
    }
}

private fun FlowContent.terminalBody(view: RoadmapGraphView, projectId: Int) {
    val stats = view.terminalStats[projectId] ?: return
    // Until a farm produces for it, "from 0 farms 0" says nothing; how many of the farms being
    // built will feed it says what is coming (frame 5A).
    val feeds = if (stats.farms == 0) {
        val feeders = view.toBuild.feedersByTerminal[projectId] ?: 0
        if (feeders == 0) "no farm feeds it" else "$feeders of the ${view.toBuild.rows.size} feed it"
    } else {
        null
    }
    if (stats.percentComplete > 0) {
        div("rmg-terminal__progress") {
            progressBar(stats.percentComplete, 100, large = true)
            span("rmg-terminal__percent") { +"${stats.percentComplete}%" }
        }
        feeds?.let { div("rmg-terminal__state rmg-tone-muted") { +it } }
    } else {
        // A 0% bar is a widget reporting nothing. The state is the thing worth the line, and it
        // is what the reader of a not-yet-started build is looking for.
        div("rmg-terminal__state rmg-tone-muted") { +listOfNotNull("not started", feeds).joinToString(" · ") }
    }
    div("rmg-deflist rmg-terminal__facts") {
        if (stats.farms > 0) {
            span("rmg-deflist__key") { +"from ${stats.farms} ${if (stats.farms == 1) "farm" else "farms"}" }
            span { +RoadmapGraphLayout.format(stats.fromFarms) }
        }
        // "now", because the number moves when the farms being built come online.
        span("rmg-deflist__key") { +"by hand now" }
        span { +RoadmapGraphLayout.format(stats.byHand) }
        // Indented under "by hand now" because these two add up to it (MCO-572, frame 4A). Beside the
        // graph they are cut when nothing is promised — "yours either way" would only repeat the line
        // above. With nothing producing (5A) every panel carries them, "promised none" included, so
        // the row of panels reads as one comparison.
        stats.split?.takeIf { it.promised > 0 || !view.producing }?.let { split ->
            span("rmg-deflist__key rmg-deflist__key--sub") { +"promised" }
            span("rmg-tone-muted") { +if (split.promised > 0) RoadmapGraphLayout.format(split.promised) else "none" }
            span("rmg-deflist__key rmg-deflist__key--sub") { +"yours either way" }
            span("rmg-tone-muted") { +RoadmapGraphLayout.format(split.eitherWay) }
        }
        span("rmg-deflist__key") { +"craft steps" }
        span { +"${RoadmapGraphLayout.format(stats.craftRows.toLong())} rows" }
        // Cut rather than shown as zero: a row reading "open questions 0" reports nothing.
        if (stats.openQuestions > 0) {
            span("rmg-deflist__key") { +"open questions" }
            span("rmg-tone-amber") { +"${stats.openQuestions}" }
        }
    }
}

/**
 * The final projects past the three panels. The "+N more" node used to point at the table view for
 * them; with that gone (MCO-529) they are listed here, each a link, so none is unreachable from the
 * page that counted it.
 */
private fun FlowContent.moreFinalProjectsSection(view: RoadmapGraphView) {
    if (view.hiddenTerminals.isEmpty()) return
    div("rmg-section rmg-unchained") {
        div("rmg-unchained__head") {
            sectionHeading { +"MORE FINAL PROJECTS · ${view.hiddenTerminals.size}" }
            span("section-note") { +"past the three drawn above, smallest supply last" }
        }
        div("rmg-chips") {
            view.hiddenTerminals.forEach { terminal ->
                a(classes = "rmg-chip") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${terminal.projectId}"
                    span("rmg-chip__name") { +terminal.projectName }
                    span("rmg-chip__note rmg-tone-muted") { +RoadmapToBuild.stateLabel(terminal.state, terminal.projectId in view.started) }
                }
            }
        }
    }
}

// ---- 4. not in any chain -----------------------------------------------------------------

private fun FlowContent.unchainedSection(view: RoadmapGraphView) {
    if (view.unchained.isEmpty()) return
    div("rmg-section rmg-unchained") {
        div("rmg-unchained__head") {
            sectionHeading { +"NOT IN ANY CHAIN · ${view.unchained.size}" }
            span("section-note") { +"nothing supplies them and they supply nothing, so do them whenever" }
        }
        div("rmg-chips") {
            view.unchained.forEach { row ->
                a(classes = "rmg-chip") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${row.projectId}"
                    span("rmg-chip__name") { +row.name }
                    span("rmg-chip__note ${toneClass(row.tone)}") { +row.note }
                }
            }
        }
    }
}

// ---- 5. producing ------------------------------------------------------------------------

private fun FlowContent.producingSection(view: RoadmapGraphView) {
    if (view.producerRows.isEmpty()) return
    div("rmg-section rmg-producing") {
        div("rmg-producing__head") {
            sectionHeading {
                +"PRODUCING · ${view.producerCount} ${if (view.producerCount == 1) "FARM" else "FARMS"}"
            }
            span("section-note") { +"done, and still feeding the roadmap · items · supply lines" }
        }
        div("rmg-grid") {
            view.producerRows.forEachIndexed { index, row ->
                // Rules live on the cells, never as a gap over a tinted container: with a cell
                // count that is not a multiple of three, the trailing empty grid areas would
                // expose the container colour as a solid slab.
                val band = if ((index / 3) % 2 == 0) " rmg-grid__cell--band" else ""
                a(classes = "rmg-grid__cell$band") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${row.projectId}"
                    span { +row.name }
                    span("rmg-grid__meta") {
                        +"${RoadmapGraphLayout.format(row.items)} · ${row.edges}"
                    }
                }
            }
        }
        view.dataGaps.forEach { gap ->
            div("rmg-datagap") {
                span("rmg-datagap__text") { +gap.message }
                a(classes = "rmg-datagap__fix") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${gap.projectId}"
                    +"fix ▸"
                }
            }
        }
    }
}

// ---- 6. stopped --------------------------------------------------------------------------

/**
 * Decommissioned farms (MCO-541), and what no farm covers since they stopped.
 *
 * The roadmap's edges drop a stopped farm — right for the graph, since nothing waits on it — and
 * that left the page with no trace of it: decommissioning Forever world's two largest farms nearly
 * tripled the hand list on a page that never said why. A farm whose output another still makes is
 * listed too, because "stopping it cost nothing" is also worth knowing.
 */
private fun FlowContent.stoppedSection(view: RoadmapGraphView) {
    if (view.stopped.isEmpty()) return
    div("rmg-section rmg-stopped") {
        div("rmg-stopped__head") {
            sectionHeading { +"STOPPED · ${view.stopped.size}" }
            span("section-note") { +"decommissioned, so they supply nothing now" }
        }
        div("rmg-chips") {
            view.stopped.forEach { farm ->
                a(classes = "rmg-chip") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${farm.projectId}"
                    span("rmg-chip__name") { +farm.name }
                    // A hand-list difference (MCO-572): what the final projects would still gather by
                    // hand with every farm you're building finished, that this one running would take
                    // off. No number when that could not be measured — zero would claim it costs nothing.
                    val uncovered = farm.uncoveredItems
                    when {
                        uncovered == null -> {}
                        uncovered > 0 -> span("rmg-chip__note ${toneClass(Tone.AMBER)}") {
                            +"⚠ ${RoadmapGraphLayout.format(uncovered)} items no other farm covers, built or planned"
                        }
                        else -> span("rmg-chip__note ${toneClass(Tone.MUTED)}") { +"nothing it made is missing now" }
                    }
                }
            }
        }
    }
}

/**
 * Cancelled and archived projects, folded shut at the foot of the page (MCO-692).
 *
 * The Projects tab was the only way back to them, and it is gone. Folded because they are a
 * record, not work: the roadmap was already too busy to spend another open section on projects
 * nobody is building. The summary still says how many there are, so they cannot go missing.
 */
private fun FlowContent.shelvedSection(view: RoadmapGraphView) {
    if (view.shelved.isEmpty()) return
    details("rmg-section rmg-shelved") {
        id = "roadmap-shelved"
        summary("rmg-shelved__head") {
            sectionHeading { +"SHELVED · ${view.shelved.size}" }
            span("section-note") { +"cancelled or archived, kept for the record" }
        }
        div("rmg-chips") {
            view.shelved.forEach { project ->
                a(classes = "rmg-chip") {
                    href = "/worlds/${view.roadmap.worldId}/projects/${project.projectId}"
                    span("rmg-chip__name") { +project.name }
                    span("rmg-chip__note ${toneClass(Tone.MUTED)}") { +project.state.label.lowercase() }
                }
            }
        }
    }
}

// ---- shared -------------------------------------------------------------------------------

private fun badgeFor(node: RoadmapNode): BadgeStatus = when {
    node.isBlocked -> BadgeStatus.BLOCKED
    node.tasksCompleted > 0 -> BadgeStatus.IN_PROGRESS
    else -> BadgeStatus.NOT_STARTED
}

private fun kindClass(kind: NodeKind): String = when (kind) {
    NodeKind.SEQUENCE -> "rmg-node--sequence"
    NodeKind.START -> "rmg-node--start"
    NodeKind.SUPPLY -> "rmg-node--supply"
    NodeKind.BUNDLE -> "rmg-node--bundle"
    NodeKind.HAND -> "rmg-node--hand"
    NodeKind.TERMINAL -> "rmg-node--terminal"
    NodeKind.PROMISED -> "rmg-node--promised"
}

private fun toneClass(tone: Tone): String = when (tone) {
    Tone.DEFAULT -> ""
    Tone.MUTED -> "rmg-tone-muted"
    Tone.GREEN -> "rmg-tone-green"
    Tone.RED -> "rmg-tone-red"
    Tone.AMBER -> "rmg-tone-amber"
    Tone.ACCENT -> "rmg-tone-accent"
    Tone.DISABLED -> "rmg-tone-disabled"
}

private fun escape(value: String): String = value
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
