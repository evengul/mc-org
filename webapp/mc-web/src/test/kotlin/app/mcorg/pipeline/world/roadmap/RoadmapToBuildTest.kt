package app.mcorg.pipeline.world.roadmap

import app.mcorg.domain.model.project.ProjectStage
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.domain.model.world.RoadmapCycle
import app.mcorg.domain.model.world.RoadmapCycleOption
import app.mcorg.domain.model.world.RoadmapEdge
import app.mcorg.domain.model.world.RoadmapLayer
import app.mcorg.domain.model.world.RoadmapNode
import app.mcorg.pipeline.minecraft.StackSizes
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-571 — the farms still to build as a set (frame 4B), with order only where an edge says so
 * (frame 4C).
 *
 * The worlds here are cut-down versions of the fixture the frames were measured on: two final
 * projects fed by finished farms, and six farms mid-build that each feed one or both directly.
 */
class RoadmapToBuildTest {

    private fun node(id: Int, name: String, state: ProjectState = ProjectState.PENDING) = RoadmapNode(
        projectId = id,
        projectName = name,
        stage = ProjectStage.PLANNING,
        state = state,
        tasksTotal = 0,
        tasksCompleted = 0,
        isBlocked = false,
        blockingProjectIds = emptyList(),
        dependentProjectIds = emptyList(),
        layer = 0,
    )

    /** `consumer` depends on `producer` for [item]. */
    private fun edge(consumer: RoadmapNode, producer: RoadmapNode, item: String?, qty: Long?) = RoadmapEdge(
        fromNodeId = consumer.projectId,
        fromNodeName = consumer.projectName,
        toNodeId = producer.projectId,
        toNodeName = producer.projectName,
        isBlocking = producer.state != ProjectState.DONE,
        itemName = item,
        quantity = qty,
    )

    private fun roadmap(nodes: List<RoadmapNode>, edges: List<RoadmapEdge>, cycles: List<RoadmapCycle> = emptyList()) =
        Roadmap(
            worldId = 1,
            worldName = "Test world",
            nodes = nodes,
            edges = edges,
            layers = listOf(RoadmapLayer(0, nodes.map { it.projectId }, nodes.size)),
            cycles = cycles,
        )

    private val moss = node(1, "Moss farm", ProjectState.DONE)
    private val yams = node(10, "Storage System YAMS", ProjectState.ACTIVE)
    private val library = node(11, "Copper Library", ProjectState.ACTIVE)
    private val witch = node(20, "Witch hut farm", ProjectState.ACTIVE)
    private val cobble = node(21, "Cobble farm", ProjectState.ACTIVE)
    private val iron = node(22, "Earlygame iron farm", ProjectState.PAUSED)
    private val bartering = node(23, "Bartering setup")
    private val guardian = node(24, "Guardian farm")
    private val wither = node(25, "Wither rose farm")

    /** Frame 4B's world: nothing among the six waits on another. */
    private fun partiallyBuilt(extra: List<RoadmapEdge> = emptyList(), cycles: List<RoadmapCycle> = emptyList()) =
        roadmap(
            listOf(moss, yams, library, witch, cobble, iron, bartering, guardian, wither),
            listOf(
                edge(yams, moss, "Moss Block", 2_887),
                edge(library, moss, "Moss Block", 24),
                edge(yams, witch, "Redstone Dust", 84_194),
                edge(library, witch, "Redstone Dust", 983),
                edge(yams, cobble, "Cobblestone", 51_092),
                edge(yams, iron, "Iron Ingot", 30_000),
                edge(library, iron, "Iron Ingot", 2_999),
                edge(yams, bartering, "Quartz", 19_000),
                edge(library, bartering, "Quartz", 891),
                edge(yams, guardian, "Prismarine Shard", 85),
                edge(yams, wither, "Wither Rose", 2_000),
                edge(library, wither, "Wither Rose", 828),
            ) + extra,
            cycles,
        )

    /** The witch hut and cobble farms have something collected — frame 4B's "two building". */
    private val startedFarms = setOf(witch.projectId, cobble.projectId)

    private fun toBuildOf(world: Roadmap, started: Set<Int> = startedFarms) =
        RoadmapToBuild.of(world, RoadmapGraphLayout.terminalsOf(world), started)

    // ---- 4B: a set, sorted by state then name -----------------------------------------------

    @Test
    fun `every unbuilt farm feeding a goal is listed, building first, then paused, then planned`() {
        val toBuild = toBuildOf(partiallyBuilt())

        assertEquals(
            listOf(
                "Cobble farm", "Witch hut farm",
                "Earlygame iron farm",
                "Bartering setup", "Guardian farm", "Wither rose farm",
            ),
            toBuild.rows.map { it.name },
        )
        assertTrue(toBuild.rows.none { it.name == "Moss farm" }, "a finished farm is supply, not work")
        assertTrue(toBuild.rows.all { it.depth == 0 && it.waitsOn.isEmpty() }, "nothing orders them")
        assertTrue(toBuild.ordered.isEmpty())
    }

    @Test
    fun `a row names what it supplies in panel order, and sums those supply lines`() {
        val rows = toBuildOf(partiallyBuilt()).rows.associateBy { it.name }

        val witchRow = rows.getValue("Witch hut farm")
        assertEquals(listOf("Storage System YAMS", "Copper Library"), witchRow.supplies)
        assertEquals("Storage System YAMS + Copper Library", RoadmapToBuild.suppliesText(witchRow.supplies))
        assertEquals(85_177, witchRow.items)

        val cobbleRow = rows.getValue("Cobble farm")
        assertEquals("Storage System YAMS only", RoadmapToBuild.suppliesText(cobbleRow.supplies))
    }

    @Test
    fun `one item is a figure in shulker boxes, and a wait names it under the farm`() {
        val stacks = StackSizes(mapOf("Prismarine Shard" to 64, "Cobblestone" to 64))
        val guardianRow = toBuildOf(partiallyBuilt()).rows.single { it.name == "Guardian farm" }
        assertEquals("2 st Prismarine Shard", RoadmapToBuild.itemsText(guardianRow, stacks))

        val rows = toBuildOf(chained()).rows
        assertEquals("for 3 sb Cobblestone", RoadmapToBuild.waitLine(rows[1].waitsOn.single(), stacks))
    }

    @Test
    fun `the order line says how the farms are ordered in one plain sentence`() {
        assertEquals(
            "Build the first two in this order, before the three goals. The other four can be built in any order.",
            RoadmapToBuild.orderLine(toBuildOf(chained()), goals = 3),
        )
        assertEquals("They can be built in any order.", RoadmapToBuild.orderLine(toBuildOf(partiallyBuilt()), goals = 3))
    }

    @Test
    fun `a farm sending one material names it, so a small number keeps its unit`() {
        val guardianRow = toBuildOf(partiallyBuilt()).rows.single { it.name == "Guardian farm" }

        assertEquals("85 Prismarine Shard", RoadmapToBuild.itemsText(guardianRow, StackSizes.UNKNOWN))
    }

    @Test
    fun `upcoming supply is what the unbuilt farms together send each panel`() {
        val toBuild = toBuildOf(partiallyBuilt())

        assertEquals(84_194L + 51_092 + 30_000 + 19_000 + 85 + 2_000, toBuild.upcomingByTerminal[yams.projectId])
        assertEquals(983L + 2_999 + 891 + 828, toBuild.upcomingByTerminal[library.projectId])
    }

    @Test
    fun `the order line says there is none when nothing orders the farms`() {
        val toBuild = toBuildOf(partiallyBuilt())

        assertEquals(listOf("Cobble farm", "Witch hut farm"), toBuild.inProgress.map { it.name })
        assertEquals("They can be built in any order.", RoadmapToBuild.orderLine(toBuild, goals = 2))
    }

    @Test
    fun `ACTIVE with nothing collected or done reads planned, not building`() {
        // MCO-579: an import arrives ACTIVE whether or not anyone has touched it.
        val toBuild = toBuildOf(partiallyBuilt(), started = emptySet())

        assertTrue(toBuild.inProgress.isEmpty())
        assertEquals("○ planned", toBuild.rows.single { it.name == "Witch hut farm" }.label)
        assertEquals("‖ paused", toBuild.rows.single { it.name == "Earlygame iron farm" }.label, "paused is declared")
    }

    @Test
    fun `a planned farm with something collected is building`() {
        val toBuild = toBuildOf(partiallyBuilt(), started = setOf(bartering.projectId))

        assertEquals(listOf("Bartering setup"), toBuild.inProgress.map { it.name })
        assertEquals("Bartering setup", toBuild.rows.first().name, "building sorts first")
    }

    @Test
    fun `a goal past the panels reads planned or building by the same rule as a farm`() {
        assertEquals("○ planned", RoadmapToBuild.stateLabel(ProjectState.ACTIVE, started = false), "an untouched import")
        assertEquals("◐ building", RoadmapToBuild.stateLabel(ProjectState.PENDING, started = true))
        assertEquals("‖ paused", RoadmapToBuild.stateLabel(ProjectState.PAUSED, started = true))
    }

    // ---- 5A: nothing built yet -----------------------------------------------------------------

    /** Frame 5A's world, cut down: every farm planned, nothing ordered. */
    private fun nothingBuilt() = partiallyBuilt().let { world ->
        world.copy(nodes = world.nodes.map { if (it.projectId in 20..25) it.copy(state = ProjectState.PENDING) else it })
    }

    @Test
    fun `with one state and no order, the table groups by where each farm's output goes`() {
        val world = nothingBuilt()
        val terminals = RoadmapGraphLayout.terminalsOf(world)
        val grouped = assertNotNull(RoadmapToBuild.groupsOf(RoadmapToBuild.of(world, terminals), terminals))

        assertEquals("planned", grouped.stateWord)
        assertEquals(
            listOf(
                listOf("Storage System YAMS", "Copper Library") to
                    listOf("Bartering setup", "Earlygame iron farm", "Witch hut farm", "Wither rose farm"),
                listOf("Storage System YAMS") to listOf("Cobble farm", "Guardian farm"),
            ),
            grouped.groups.map { it.supplies to it.rows.map { row -> row.name } },
            "the farms feeding most first, then one group per goal, name order inside",
        )
        assertEquals(listOf("Copper Library"), grouped.emptyFinals, "no farm feeds the Library alone")
    }

    @Test
    fun `state that still separates the rows keeps the plain table`() {
        val world = partiallyBuilt()

        assertNull(RoadmapToBuild.groupsOf(toBuildOf(world), RoadmapGraphLayout.terminalsOf(world)))
    }

    @Test
    fun `order keeps the plain table, so a chained farm stays under the one it waits on`() {
        val world = nothingBuilt().let { it.copy(edges = it.edges + edge(iron, cobble, "Cobblestone", 3_787)) }
        val terminals = RoadmapGraphLayout.terminalsOf(world)

        assertNull(RoadmapToBuild.groupsOf(RoadmapToBuild.of(world, terminals), terminals))
    }

    @Test
    fun `with nothing producing, goals rank by what the farms being built will supply`() {
        val slime = node(12, "New slime farm", ProjectState.ACTIVE)
        // The moss farm too: nothing produces, so every goal's supply ties at zero.
        val world = nothingBuilt().let { w ->
            w.copy(nodes = w.nodes.map { if (it.projectId == moss.projectId) it.copy(state = ProjectState.PENDING) else it } + slime)
        }
        // Demand alone would put the hand-only slime farm second: 100,000 against the Library's 7,000.
        val demand = mapOf(yams.projectId to 240_000L, slime.projectId to 100_000L, library.projectId to 7_000L)

        assertEquals(
            listOf("Storage System YAMS", "Copper Library", "New slime farm"),
            RoadmapGraphLayout.terminalsOf(world, demand).map { it.projectName },
        )
    }

    @Test
    fun `each goal knows how many of the farms being built will feed it`() {
        val toBuild = toBuildOf(nothingBuilt())

        assertEquals(6, toBuild.feedersByTerminal[yams.projectId])
        assertEquals(4, toBuild.feedersByTerminal[library.projectId])
    }

    // ---- 4C: the band comes back for the chain only -------------------------------------------

    /** Fixture 5 after the cycle was answered cobble-first: the iron farm waits on the cobble farm. */
    private fun chained() = partiallyBuilt(extra = listOf(edge(iron, cobble, "Cobblestone", 3_787)))

    @Test
    fun `a line of farms is numbered and listed first, each saying what it waits on`() {
        val rows = toBuildOf(chained()).rows

        assertEquals(
            listOf(
                "Cobble farm", "Earlygame iron farm",
                "Witch hut farm",
                "Bartering setup", "Guardian farm", "Wither rose farm",
            ),
            rows.map { it.name },
            "the paused iron farm leaves its state group to follow the cobble farm",
        )
        assertEquals(listOf(1, 2, null, null, null, null), rows.map { it.step })
        assertEquals("for 3,787 Cobblestone", RoadmapToBuild.waitLine(rows[1].waitsOn.single(), StackSizes.UNKNOWN))
        assertEquals("Cobble farm", rows[1].waitsOn.single().name)
    }

    @Test
    fun `waiting on a farm does not change what a row says it supplies`() {
        val cobbleRow = toBuildOf(chained()).rows.single { it.name == "Cobble farm" }

        assertEquals(listOf("Storage System YAMS"), cobbleRow.supplies, "the iron farm is not a goal")
        assertEquals(51_092, cobbleRow.items, "3,787 to the iron farm is order, not supply to a build")
    }

    @Test
    fun `a total order is a numbered chain, not a band`() {
        // 5B: every ordered farm has at most one farm right before it and one after.
        val toBuild = toBuildOf(chained())

        assertEquals(setOf(cobble.projectId, iron.projectId), toBuild.ordered)
        assertEquals(listOf("Cobble farm", "Earlygame iron farm"), toBuild.chain?.map { it.name })
    }

    @Test
    fun `waits a longer path already implies are not order, so a fan of them is still one line`() {
        // World 22's shape: the bartering farm waits on the cobble and iron farms, and the tree farm
        // on all of them — but as an order each is one step after the farm right before it.
        val tree = node(26, "Tree farm")
        val world = partiallyBuilt(
            extra = listOf(
                edge(iron, cobble, "Cobblestone", 3_787),
                edge(bartering, iron, "Iron Ingot", 2_080),
                edge(bartering, cobble, "Cobblestone", 3_177),
                edge(tree, bartering, "Obsidian", 400),
                edge(tree, iron, "Iron Ingot", 1_044),
                edge(tree, cobble, "Cobblestone", 3_419),
                edge(yams, tree, "Cherry Log", 16),
            )
        ).let { it.copy(nodes = it.nodes + tree) }

        val toBuild = toBuildOf(world)

        assertEquals(
            listOf("Cobble farm", "Earlygame iron farm", "Bartering setup", "Tree farm"),
            toBuild.chain?.map { it.name },
        )
        assertEquals(
            listOf("Bartering setup", "Earlygame iron farm", "Cobble farm"),
            toBuild.rows.single { it.name == "Tree farm" }.waitsOn.map { it.name },
            "the table still names every farm it waits on, the one right before it first",
        )
    }

    @Test
    fun `the reduction keeps a wait only when no longer path says it`() {
        val reduced = RoadmapToBuild.transitiveReduction(listOf(2 to 1, 3 to 2, 3 to 1, 4 to 3, 4 to 1))

        assertEquals(mapOf(2 to listOf(1), 3 to listOf(2), 4 to listOf(3)), reduced)
        assertEquals(listOf(1, 2, 3, 4), RoadmapToBuild.totalOrderOf(setOf(1, 2, 3, 4), reduced))
    }

    @Test
    fun `a fork is not a total order`() {
        val reduced = RoadmapToBuild.transitiveReduction(listOf(2 to 1, 3 to 1))

        assertNull(RoadmapToBuild.totalOrderOf(setOf(1, 2, 3), reduced))
    }

    @Test
    fun `an unbuilt farm whose output a running farm already covers is not waited on`() {
        // MCO-466: a planned farm does not block for an item an operational farm already supplies.
        val covered = edge(iron, cobble, "Cobblestone", 3_787).copy(isBlocking = false)
        val toBuild = toBuildOf(partiallyBuilt(extra = listOf(covered)))

        assertTrue(toBuild.ordered.isEmpty())
        assertTrue(toBuild.rows.all { it.depth == 0 })
    }

    @Test
    fun `two farms waiting on the same one are stacked, not chained to each other`() {
        val toBuild = toBuildOf(
            partiallyBuilt(
                extra = listOf(
                    edge(iron, cobble, "Cobblestone", 3_787),
                    edge(wither, cobble, "Cobblestone", 500),
                )
            )
        )
        assertNull(toBuild.chain, "a fork is a partial order, so it is not numbered")
        val byName = toBuild.rows.associateBy { it.name }

        assertEquals(0, byName.getValue("Cobble farm").depth, "where the order starts")
        assertEquals(1, byName.getValue("Earlygame iron farm").depth)
        assertEquals(1, byName.getValue("Wither rose farm").depth, "two farms waiting on the same one sit side by side, not under each other")
        assertEquals("Cobble farm", byName.getValue("Earlygame iron farm").waitsOn.single().name)
        assertEquals(
            "A farm that waits is indented below the farms it waits on. The other three can be built in any order.",
            RoadmapToBuild.orderLine(toBuild, goals = 2),
        )
    }

    @Test
    fun `a deep line is a numbered chain, every farm in it`() {
        val chain = (30..37).map { node(it, "Link $it") }
        val final = node(99, "Megabase", ProjectState.ACTIVE)
        val done = node(98, "Old farm", ProjectState.DONE)
        val edges = listOf(edge(final, done, "Stone", 10), edge(final, chain.last(), "Thing", 10)) +
            chain.zipWithNext().map { (a, b) -> edge(b, a, "Thing", 10) }
        val toBuild = RoadmapToBuild.of(roadmap(chain + final + done, edges), listOf(final))

        assertEquals(chain.map { it.projectName }, toBuild.chain?.map { it.name }, "a list has no column cap")
        assertEquals((1..8).toList(), toBuild.rows.map { it.step })
    }


    @Test
    fun `a farm feeding only another farm says which, rather than nothing`() {
        val gunpowder = node(26, "Creeper farm")
        val toBuild = toBuildOf(
            partiallyBuilt(extra = listOf(edge(cobble, gunpowder, "Gunpowder", 20))).let { it.copy(nodes = it.nodes + gunpowder) }
        )
        val row = toBuild.rows.single { it.name == "Creeper farm" }

        assertEquals(listOf("Cobble farm"), row.supplies)
        assertEquals(listOf("Creeper farm", "Cobble farm"), toBuild.chain?.map { it.name }, "the cobble farm now waits on it")
    }

    // ---- an unanswered loop is not an order -----------------------------------------------------

    @Test
    fun `before the cycle is answered both farms read unsettled, flat, and no band appears`() {
        // RoadmapCycles set the smaller claim aside, which leaves iron → cobble standing — exactly
        // the chain the page must not draw until somebody says which comes first.
        val cycle = RoadmapCycle(
            projectIds = listOf(cobble.projectId, iron.projectId),
            projectNames = listOf(cobble.projectName, iron.projectName),
            options = emptyList(),
            breaking = RoadmapCycleOption(
                cobble.projectId, cobble.projectName, iron.projectId, iron.projectName, "Iron Ingot", 1_856,
            ),
        )
        val toBuild = toBuildOf(partiallyBuilt(extra = listOf(edge(iron, cobble, "Cobblestone", 3_787)), cycles = listOf(cycle)))

        val unsettled = toBuild.rows.filter { it.unsettled }.map { it.name }.toSet()
        assertEquals(setOf("Cobble farm", "Earlygame iron farm"), unsettled)
        assertTrue(toBuild.rows.all { it.depth == 0 }, "neither is indented")
        assertTrue(toBuild.rows.all { it.waitsOn.isEmpty() })
        assertEquals("Which farm comes first is not settled yet, so none of them has an order.", RoadmapToBuild.orderLine(toBuild, goals = 2))
    }

    @Test
    fun `a line hanging off an unanswered loop is not numbered, since the loop's other farm may come first`() {
        // Bartering waits on the iron farm, and nothing else orders them — a line of two, except
        // that the cobble farm may yet come before the iron farm.
        val cycle = RoadmapCycle(
            projectIds = listOf(cobble.projectId, iron.projectId),
            projectNames = listOf(cobble.projectName, iron.projectName),
            options = emptyList(),
            breaking = RoadmapCycleOption(
                cobble.projectId, cobble.projectName, iron.projectId, iron.projectName, "Iron Ingot", 1_856,
            ),
        )
        val world = partiallyBuilt(
            extra = listOf(edge(iron, cobble, "Cobblestone", 3_787), edge(bartering, iron, "Iron Ingot", 2_080)),
            cycles = listOf(cycle),
        )

        val toBuild = toBuildOf(world)

        assertNull(toBuild.chain)
        assertTrue(toBuild.rows.all { it.step == null })
    }

    // ---- the graph without a band ------------------------------------------------------------

    @Test
    fun `with farms producing, the graph has no band, only a upcoming tab roped into each panel it feeds`() {
        val world = partiallyBuilt()
        val toBuild = toBuildOf(world)
        val producers = listOf(
            RoadmapGraphLayout.Producer(
                1, "Moss farm", 2_911, 2, itemsByTerminal = mapOf(yams.projectId to 2_887L, library.projectId to 24L),
            ),
        )

        val graph = assertNotNull(
            RoadmapGraphLayout.of(
                world, producers, null,
                upcoming = RoadmapGraphLayout.Upcoming(toBuild.rows.size, toBuild.upcomingByTerminal),
                stacks = StackSizes.UNKNOWN,
            )
        )

        assertTrue(
            graph.nodes.none {
                it.kind == RoadmapGraphLayout.NodeKind.START || it.kind == RoadmapGraphLayout.NodeKind.SEQUENCE
            },
            "the farms still to build are a table now, not a band",
        )
        assertTrue(graph.nodes.none { it.projectId in toBuild.rows.map { row -> row.projectId } }, "nor in the column")
        val tab = graph.nodes.single { it.kind == RoadmapGraphLayout.NodeKind.UPCOMING }
        assertEquals("Upcoming farms", tab.title)
        assertEquals("6 farms to build, listed above", tab.subLines.single().text)

        val ropes = graph.edges.filter { it.key.startsWith("upcoming-") }
        assertEquals(setOf("upcoming-10", "upcoming-11"), ropes.map { it.key }.toSet())
        assertTrue(ropes.all { it.dashed }, "upcoming supply is the legend's ┄")

        val panels = graph.nodes.filter { it.kind == RoadmapGraphLayout.NodeKind.TERMINAL }
        assertEquals(RoadmapGraphLayout.TERMINAL_TOP, panels.first().y, "panels rise into the band's old space")
        assertTrue(tab.y + tab.height < panels.first().y, "the tab sits above the top panel")
        panels.forEach { assertTrue(it.x + it.width < graph.width, "${it.title} leaves no room for the ropes") }
    }

    @Test
    fun `a panel nothing unbuilt feeds gets no upcoming rope`() {
        val castle = node(12, "Deepslate castle", ProjectState.ACTIVE)
        val world = partiallyBuilt().let { it.copy(nodes = it.nodes + castle) }
        val toBuild = RoadmapToBuild.of(world, RoadmapGraphLayout.terminalsOf(world, mapOf(castle.projectId to 23_000L)))

        val graph = assertNotNull(
            RoadmapGraphLayout.of(
                world, emptyList(), null, mapOf(castle.projectId to 23_000L),
                upcoming = RoadmapGraphLayout.Upcoming(toBuild.rows.size, toBuild.upcomingByTerminal),
                stacks = StackSizes.UNKNOWN,
            )
        )

        assertTrue(graph.edges.none { it.key == "upcoming-12" })
    }
}
