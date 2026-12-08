package app.mcorg.pipeline.world.roadmap

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.domain.model.world.RoadmapNode
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.GetUnfinishedProductionsStep
import app.mcorg.pipeline.resources.ScenarioDemand
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.pipeline.world.commonsteps.UpdateWorldLastOpenedStep
import app.mcorg.pipeline.world.roadmap.ordering.GetManualOrderingsStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.pages.RoadmapGraphView
import app.mcorg.presentation.templated.dsl.pages.roadmapGraphPage
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import app.mcorg.domain.model.minecraft.MinecraftVersion
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * `GET /worlds/{worldId}/roadmap` (MCO-288, graph view MCO-469) — the world's derived
 * project sequence.
 *
 * Read-only, so world membership (enforced by the route's plugins) is the whole
 * authorization story; the admin check only decides what the header offers.
 *
 * One view. There used to be a second, a table of every project at `?view=table`, kept as the
 * form that survived hundreds of rows, a screen reader and a 375px viewport. The graph page now
 * carries its own table of the work (TO BUILD), its own 375px layout and its own nothing-built
 * state, so the table was a second place for every fix to land and was removed (MCO-529). An old
 * `?view=table` link lands here like any other.
 */
suspend fun ApplicationCall.handleGetWorldRoadmap() {
    val user = getUser()
    val worldId = getWorldId()
    // Neither of these needs the roadmap, so they go out alongside it (MCO-822).
    coroutineScope {
        // Best-effort, as on the Projects tab: the Worlds page's "opened Xh ago" and its sort read
        // this. The roadmap is what a world opens to (MCO-474), so it has to be recorded here too.
        launch { UpdateWorldLastOpenedStep(user.id).process(worldId) }
        val isAdmin = async { ValidateWorldMemberRole<Unit>(user, Role.ADMIN, worldId).process(Unit) is Result.Success }

        handlePipeline(
            onSuccess = { roadmap: Roadmap ->
                respondHtml(roadmapGraphPage(user, graphViewOf(roadmap), isWorldAdmin = isAdmin.await()))
            }
        ) {
            GetWorldRoadMapStep(worldId).run(Unit)
        }
    }
}

/**
 * Assembles everything the graph template renders.
 *
 * Producers, the farms still to build and both list sections all come out of the roadmap's own
 * edges — one derivation, so the graph cannot disagree with the table about what blocks
 * what. Only each goal's plan totals need reads of their own, and those degrade to
 * zeroes rather than failing the page.
 */
internal suspend fun graphViewOf(roadmap: Roadmap): RoadmapGraphView = coroutineScope {
    // The reads go out in two waves (MCO-822): everything keyed by the world id at once, then what
    // is keyed by the goals drawn. Each degrades to empty on its own, as it did read in series.
    // Each project's planned demand, farm and hand alike: what ranks the goals, and what
    // lets a build that is nothing but hand work count as one. Degrades to ranking by supply lines.
    val demandRead = async { GetWorldDemandTotalsStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    // The roster reads `project_dependencies` directly rather than filtering [roadmap.edges]:
    // the derived edge set carries no row ids and no reasons, so it can say that a hand-made
    // ordering exists but not which row to remove. Degrades to an empty roster rather than
    // failing the page, exactly as the goals' totals do.
    val manualOrderingsRead = async { GetManualOrderingsStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    // "Building" is read from progress rather than declared state (MCO-579).
    val startedRead = async { GetStartedProjectsStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    // One item's figure is in shulker boxes (MCO-726, Q5); plain counts where a stack size is unknown.
    val stackSizesRead = async { GetStackSizesByNameStep.process(roadmap.worldId).getOrNull() ?: StackSizes.UNKNOWN }
    // Whatever makes something; the rows of TO BUILD that are not farms have nothing to gather instead.
    val farmsRead = async { GetFarmIdsStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    // Decommissioned farms have no edges, so nothing below would ever mention them (MCO-541).
    val stoppedFarmsRead = async { GetStoppedFarmsStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    val productionsRead = async { GetUnfinishedProductionsStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    val gatheredRead = async { GetGatherProgressStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }
    val makesNothingRead = async { GetMakesNothingStep(roadmap.worldId).process(Unit).getOrNull().orEmpty() }

    // Every project the world drains into, not the one that won a tie-break (MCO-563). Only the
    // ones drawn as panels need numbers of their own.
    val demand = demandRead.await()
    val terminals = RoadmapGraphLayout.terminalsOf(roadmap, demand)
    val drawn = terminals.take(RoadmapGraphLayout.MAX_TERMINALS)
    val drawnIds = drawn.mapTo(mutableSetOf()) { it.projectId }
    // One statement each for every drawn goal, not one per goal (MCO-822).
    val graphDataRead = async { GetRoadmapGraphDataStep(drawnIds).process(Unit).getOrNull().orEmpty() }
    val handMaterialsRead = async { GetHandMaterialsStep(drawnIds).process(Unit).getOrNull().orEmpty() }
    val demandItemsRead = async { GetDemandItemIdsStep(drawnIds).process(Unit).getOrNull().orEmpty() }
    val manualOrderings = manualOrderingsRead.await()
    // The column is about the goals drawn; the grid below is about the whole world, so a
    // farm feeding nothing drawn still appears in some section.
    val columnProducers = producersOf(roadmap, drawnIds)
    val allProducers = allProducersOf(roadmap)

    val graphDataByGoal = graphDataRead.await()
    val graphData = drawn.associate { terminal -> terminal.projectId to (graphDataByGoal[terminal.projectId] ?: RoadmapGraphData.EMPTY) }

    // The farms still to build are a set rather than a queue (MCO-571): a TO BUILD table, and a band
    // for whatever order really exists among them — a numbered list when that order is total (5B). The same in every world (MCO-544, frame 5A) — a
    // world where nothing produces yet is the same page with no supply column, not a second page.
    val started = startedRead.await()
    val toBuild = RoadmapToBuild.of(roadmap, terminals, started)
    val producing = columnProducers.isNotEmpty()

    val stackSizes = stackSizesRead.await()
    val farms = farmsRead.await()
    val stoppedFarms = stoppedFarmsRead.await()

    // "upcoming" and "by hand after them", and what each stopped farm costs (MCO-572): differences
    // between hand lists, so each needs a plan derived as if farms were built. Cached; see
    // [ScenarioDemand]. The split is drawn whichever layout the world gets — a fresh world is where
    // most of its hand list is already spoken for by farms the user has just created.
    val building = toBuild.rows.mapTo(mutableSetOf()) { it.projectId }
    val productions = productionsRead.await()
    val demandItems = demandItemsRead.await()
    // A total order (5B) also asks for each prefix of it built — "hand list left after" each step.
    val chain = toBuild.chain?.map { it.projectId }.orEmpty()
    val prefixes = HandListSplit.chainPrefixes(chain, drawnIds, productions, demandItems)
    val wanted = HandListSplit.wanted(drawnIds, building, stoppedFarms.map { it.projectId }, productions, demandItems)
        .mapValues { (panel, sets) -> (sets + prefixes[panel].orEmpty()).distinct() }
    val scenarioTotals = ScenarioDemand.handTotals(roadmap.worldId, wanted, productions)
    val chainLeftAfter = HandListSplit.leftAfter(
        chain, drawnIds.associateWith { graphData.getValue(it).byHand }, scenarioTotals, productions, demandItems,
    )
    val splits = drawnIds.associateWith { id ->
        val byHand = graphData.getValue(id).byHand
        val asIfBuilt = if (building.isEmpty()) byHand else scenarioTotals[id]?.get(building)
        HandListSplit.split(byHand, asIfBuilt)
    }
    val stopped = stoppedFarms.map { farm ->
        farm.copy(
            uncoveredItems = HandListSplit.stoppedCost(
                farm.projectId, drawnIds, building, splits.mapValues { it.value?.eitherWay }, scenarioTotals,
                productions, demandItems,
            )
        )
    }

    val gathered = gatheredRead.await()
    val terminalStats = drawn.associate { terminal ->
        val data = graphData.getValue(terminal.projectId)
        val percent = gathered[terminal.projectId]?.percent ?: 0
        terminal.projectId to RoadmapGraphLayout.TerminalStats(
            fromFarms = data.fromFarms,
            byHand = data.byHand,
            craftRows = data.craftRows,
            openQuestions = data.openQuestions,
            percentComplete = percent,
            // The same set the column draws, so "from 16 farms" and the run headers count the
            // same farms — a panel claiming more suppliers than the column shows is the kind of
            // disagreement this page exists to avoid.
            farms = columnProducers.count { (it.itemsByTerminal[terminal.projectId] ?: 0L) > 0 },
            split = splits[terminal.projectId],
        )
    }
    val handMaterials = handMaterialsRead.await()
    val handGathered = handGatheredOf(
        drawn.associate { it.projectId to handMaterials[it.projectId].orEmpty() }
    )?.let { hand ->
        hand.copy(upcoming = splits.values.sumOf { it?.upcoming ?: 0L })
    }

    // With no farm producing there is no column to lay out, and the page draws the panels as a row
    // instead (frame 5A) — so there is only a graph once something feeds a drawn panel.
    val graph = if (!producing) {
        null
    } else {
        RoadmapGraphLayout.of(
            roadmap,
            columnProducers,
            handGathered,
            demand,
            upcoming = RoadmapGraphLayout.Upcoming(toBuild.rows.size, toBuild.upcomingByTerminal),
            splitRows = splits.values.any { (it?.upcoming ?: 0L) > 0 },
            stacks = stackSizes,
        )
    }

    // The heading's "Minecraft 1.21.4", read with the world's name (MCO-822), and printed as the
    // parsed version prints itself. Degrades to no version rather than failing the page.
    val version = roadmap.minecraftVersion
        ?.let { runCatching { MinecraftVersion.fromString(it).toString() }.getOrNull() }

    // A project with no edge in either direction is in nobody's chain. Split by state:
    // an unfinished one is work you can do whenever, a *finished* one that supplies
    // nothing is a data gap — it was built, so something should be flowing out of it.
    // A goal that is nothing but hand work has no edge either, and it is not
    // do-whenever: it has a panel, or a place in "+N more" past the cap. Every goal is
    // excluded, not only the drawn ones, so none is listed twice.
    val terminalIds = terminals.mapTo(mutableSetOf()) { it.projectId }
    val connected = roadmap.edges.flatMapTo(mutableSetOf()) { listOf(it.fromNodeId, it.toNodeId) }
    val isolated = roadmap.nodes.filter { it.projectId !in connected && it.projectId !in terminalIds }

    // PRODUCING is every finished project that declares a production, with an edge or without one
    // (MCO-727): a farm whose output nothing needs yet still has a home, and says so.
    val producerRows = allProducers
        .sortedWith(compareByDescending<RoadmapGraphLayout.Producer> { it.items }.thenBy { it.name })
        .map { RoadmapGraphView.ProducerRow(projectId = it.projectId, name = it.name, items = it.items, edges = it.edges) } +
        roadmap.nodes
            .filter { it.state == ProjectState.DONE && it.projectId in farms && allProducers.none { p -> p.projectId == it.projectId } }
            .sortedBy { it.projectName }
            .map { RoadmapGraphView.ProducerRow(it.projectId, it.projectName, items = 0, edges = 0, suppliesNothing = true) }

    // DONE is the rest of the finished projects: they declare nothing and feed nothing. The player
    // either adds what they make or says they make nothing (MCO-727).
    val makesNothing = makesNothingRead.await()
    val producerIds = producerRows.mapTo(mutableSetOf()) { it.projectId }
    val doneRows = roadmap.nodes
        .filter { it.state == ProjectState.DONE && it.projectId !in producerIds && it.projectId !in farms }
        .sortedBy { it.projectName }
        .map { RoadmapGraphView.DoneRow(it.projectId, it.projectName, makesNothing = it.projectId in makesNothing) }

    RoadmapGraphView(
        roadmap = roadmap,
        graph = graph,
        toBuild = toBuild,
        producing = producing,
        producerCount = producerRows.size,
        // Every project, the ones a farm is gathered instead of included: all of them are in the world.
        stackSizes = stackSizes,
        projectCount = roadmap.nodes.size + roadmap.gatheringInstead.size,
        minecraftVersion = version,
        finalProjectCount = terminals.size,
        handTotals = handGathered,
        hiddenTerminals = terminals.drop(RoadmapGraphLayout.MAX_TERMINALS),
        chainLeftAfter = chainLeftAfter,
        byHandNow = graphData.values.sumOf { it.byHand },
        started = started,
        gathered = gathered,
        farms = farms,
        stopped = stopped,
        producerRows = producerRows,
        done = doneRows,
        unchained = isolated
            .filter { !it.state.isTerminal }
            .map {
                val progress = gathered[it.projectId]?.takeIf { g -> g.required > 0 }
                // Green when the measure the note shows is complete — a green "0 / 64 gathered"
                // because every task happened to be ticked would contradict itself.
                val complete = if (progress != null) {
                    progress.collected >= progress.required
                } else {
                    it.tasksTotal > 0 && it.tasksCompleted >= it.tasksTotal
                }
                RoadmapGraphView.UnchainedRow(
                    projectId = it.projectId,
                    name = it.projectName,
                    note = progress?.let(::gatheredText) ?: taskNoteFor(it),
                    tone = if (complete) RoadmapGraphLayout.Tone.GREEN else RoadmapGraphLayout.Tone.MUTED,
                )
            },
        terminals = drawn,
        terminalStats = terminalStats,
        manualEdgeNote = manualEdgeNoteFor(roadmap),
        manualOrderings = manualOrderings,
        // What the roster contrasts itself against. An edge that names a resource was derived
        // from a farm's output meeting a project's demand; nobody typed it, and it cannot be
        // deleted from the roster — which is what the section's footer note says.
        generatedEdgeCount = roadmap.edges.count { it.itemName != null },
        // Every shelved project, chained or not: no other section lists them, and the
        // Projects tab, which did, is gone (MCO-692). Decommissioned ones are under STOPPED already.
        shelved = roadmap.nodes
            .filter { it.state == ProjectState.SHELVED }
            .map { RoadmapGraphView.ShelvedRow(it.projectId, it.projectName, it.state) },
    )
}

/**
 * "1,234 / 5,000 gathered" — the gathered half of what the Projects tab showed on every active row
 * (MCO-692). A project with resources to gather is measured by them, as on that tab; one with
 * only tasks keeps its task count.
 */
internal fun gatheredText(progress: GatherProgress): String =
    "%,d / %,d gathered".format(Locale.ROOT, progress.collected, progress.required)

private fun taskNoteFor(node: RoadmapNode): String = when {
    node.tasksTotal == 0 -> "no tasks"
    node.tasksCompleted >= node.tasksTotal -> "${node.tasksCompleted} / ${node.tasksTotal} tasks, ready to close"
    else -> "${node.tasksCompleted} / ${node.tasksTotal} tasks"
}

/**
 * The callout under the graph — only rendered when a hand-made ordering is actually doing
 * work. A world with no manual edges has nothing to say here, and an empty callout reads
 * as a bug.
 */
private fun manualEdgeNoteFor(roadmap: Roadmap): String? {
    val manual = roadmap.edges.filter { it.itemName == null && it.isBlocking }
    if (manual.isEmpty()) return null
    // Name the pair and its direction. Naming one end alone ("New slime farm is the only
    // hand-made ordering") reads as nonsense — an ordering is a relationship, not a project.
    val pairs = manual.map { "${it.toNodeName} before ${it.fromNodeName}" }.distinct()
    val lead = if (pairs.size == 1) {
        "${pairs.first()} is the only ordering here somebody set by hand."
    } else {
        "${pairs.size} orderings here were set by hand: ${pairs.joinToString("; ")}."
    }
    return "$lead Everything else here is derived from what your projects actually need."
}
