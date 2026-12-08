package app.mcorg.pipeline.world.roadmap

import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.world.Roadmap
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
 * MCO-469 — the graph layout, tested for the worlds it was *not* drawn against.
 *
 * The design was measured on one world: 26 projects at layer 0, a three-project spine, one
 * terminal. That world is the easy case. These tests lean on the shapes that would break a
 * layout tuned to it — a large producer set, several goals, no chain at all
 * — because "works on Forever world" is exactly the failure mode a hand-authored prototype
 * invites.
 */
class RoadmapGraphLayoutTest {

    private fun node(
        id: Int,
        name: String,
        state: ProjectState = ProjectState.OPEN,
        layer: Int = 0,
        tasksTotal: Int = 0,
        tasksCompleted: Int = 0,
    ) = RoadmapNode(
        projectId = id,
        projectName = name,
        state = state,
        tasksTotal = tasksTotal,
        tasksCompleted = tasksCompleted,
        isBlocked = false,
        blockingProjectIds = emptyList(),
        dependentProjectIds = emptyList(),
        layer = layer,
    )

    /** `consumer` depends on `producer` for [item]. */
    private fun edge(consumer: RoadmapNode, producer: RoadmapNode, item: String?, qty: Long?) =
        RoadmapEdge(
            fromNodeId = consumer.projectId,
            fromNodeName = consumer.projectName,
            toNodeId = producer.projectId,
            toNodeName = producer.projectName,
            isBlocking = producer.state != ProjectState.DONE,
            itemName = item,
            quantity = qty,
        )

    private fun roadmap(nodes: List<RoadmapNode>, edges: List<RoadmapEdge>) = Roadmap(
        worldId = 1,
        worldName = "Test world",
        nodes = nodes,
        edges = edges,
        layers = listOf(RoadmapLayer(0, nodes.map { it.projectId }, nodes.size)),
    )

    private fun producer(id: Int, name: String, items: Long, edges: Int = 1) =
        RoadmapGraphLayout.Producer(id, name, items, edges)

    // ---- the phone's cards (MCO-728) -------------------------------------------------

    @Test
    fun `a goal's largest suppliers are its three biggest farms in the order the ropes rank them`() {
        val farms = listOf(
            node(1, "Small farm", ProjectState.DONE),
            node(2, "Big farm", ProjectState.DONE),
            node(3, "Mid farm", ProjectState.DONE),
            node(4, "Tiny farm", ProjectState.DONE),
        )
        val goal = node(10, "Storage System", layer = 1)
        val world = roadmap(
            farms + goal,
            farms.map { edge(goal, it, "Cobblestone", 100) },
        )
        val producers = listOf(
            RoadmapGraphLayout.Producer(1, "Small farm", 84_193, 1, itemsByTerminal = mapOf(10 to 84_193L)),
            RoadmapGraphLayout.Producer(2, "Big farm", 310_143, 1, itemsByTerminal = mapOf(10 to 310_143L)),
            RoadmapGraphLayout.Producer(3, "Mid farm", 100_000, 1, itemsByTerminal = mapOf(10 to 100_000L)),
            RoadmapGraphLayout.Producer(4, "Tiny farm", 3_461, 1, itemsByTerminal = mapOf(10 to 3_461L)),
        )

        val graph = assertNotNull(RoadmapGraphLayout.of(world, producers, null, stacks = StackSizes.UNKNOWN))

        assertEquals(
            listOf("Big farm" to 310_143L, "Mid farm" to 100_000L, "Small farm" to 84_193L),
            graph.largestSuppliers.getValue(10).map { it.name to it.items },
        )
    }

    @Test
    fun `a farm folded into the bundle still ranks among a goal's largest suppliers`() {
        val shared = (1..5).map { node(it, "Shared farm $it", ProjectState.DONE) }
        val own = node(5, "Own farm", ProjectState.DONE)
        val t = node(10, "Goal T", layer = 1)
        val u = node(11, "Goal U", layer = 1)
        val world = roadmap(
            shared + own + t + u,
            shared.flatMap { listOf(edge(t, it, "Cobblestone", 10), edge(u, it, "Cobblestone", 10)) } +
                edge(t, own, "Cobblestone", 50),
        )
        // The shared run has five farms and draws three; the last two by total are bundled
        // although it sends T far more than any drawn farm does.
        val producers = listOf(
            RoadmapGraphLayout.Producer(1, "Shared farm 1", 1000, 1, itemsByTerminal = mapOf(10 to 10L, 11 to 990L)),
            RoadmapGraphLayout.Producer(2, "Shared farm 2", 900, 1, itemsByTerminal = mapOf(10 to 10L, 11 to 890L)),
            RoadmapGraphLayout.Producer(3, "Shared farm 3", 800, 1, itemsByTerminal = mapOf(10 to 10L, 11 to 790L)),
            RoadmapGraphLayout.Producer(4, "Shared farm 4", 700, 1, itemsByTerminal = mapOf(10 to 5L, 11 to 695L)),
            RoadmapGraphLayout.Producer(6, "Shared farm 5", 650, 1, itemsByTerminal = mapOf(10 to 600L, 11 to 50L)),
            RoadmapGraphLayout.Producer(5, "Own farm", 50, 1, itemsByTerminal = mapOf(10 to 50L)),
        )

        val graph = assertNotNull(RoadmapGraphLayout.of(world, producers, null, stacks = StackSizes.UNKNOWN))

        assertTrue(graph.bundled, "the fixture must actually bundle a farm")
        assertEquals(
            listOf("Shared farm 5" to 600L, "Own farm" to 50L, "Shared farm 1" to 10L),
            graph.largestSuppliers.getValue(10).map { it.name to it.items },
        )
    }

    // ---- the words (MCO-726) ---------------------------------------------------------

    @Test
    fun `a farm sending one item says it in shulker boxes, and a split reads as a figure to a goal`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val yams = node(2, "Storage System YAMS", layer = 1)
        val world = roadmap(listOf(farm, yams), listOf(edge(yams, farm, "Cobblestone", 51_575)))
        val producers = listOf(
            RoadmapGraphLayout.Producer(1, "Cobble farm", 51_575, 1, "Cobblestone", 51_575, mapOf(2 to 51_575L)),
        )

        val graph = assertNotNull(
            RoadmapGraphLayout.of(world, producers, null, stacks = StackSizes(mapOf("Cobblestone" to 64))),
        )

        assertEquals("30 sb Cobblestone", graph.nodes.single { it.key == "supply-1" }.subLines.single().text)
        assertEquals("Goal 1 of 1", graph.nodes.single { it.key == "terminal-2" }.eyebrow)
        assertTrue(graph.groups.all { it.text == it.text.replaceFirstChar { c -> c.uppercase() } && it.text != it.text.uppercase() })
    }

    @Test
    fun `with no stack size known the figure is a plain count`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val yams = node(2, "Storage System YAMS", layer = 1)
        val world = roadmap(listOf(farm, yams), listOf(edge(yams, farm, "Cobblestone", 51_575)))
        val producers = listOf(
            RoadmapGraphLayout.Producer(1, "Cobble farm", 51_575, 1, "Cobblestone", 51_575, mapOf(2 to 51_575L)),
        )

        val graph = assertNotNull(RoadmapGraphLayout.of(world, producers, null, stacks = StackSizes.UNKNOWN))

        assertEquals("51,575 Cobblestone", graph.nodes.single { it.key == "supply-1" }.subLines.single().text)
    }

    // ---- the shape the design assumes ------------------------------------------------

    @Test
    fun `a world with no edges has no graph to draw`() {
        val only = node(1, "Lonely build")
        val graph = RoadmapGraphLayout.of(roadmap(listOf(only), emptyList()), emptyList(), null, stacks = StackSizes.UNKNOWN)

        assertNull(graph, "no chain means the page falls back to its list sections")
    }

    @Test
    fun `the terminal is the deepest node anything drains into`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val mid = node(2, "Slime farm", layer = 1)
        val build = node(3, "Storage", layer = 3)
        val edges = listOf(edge(mid, farm, "Cobblestone", 100), edge(build, mid, "Slimeball", 50))

        val terminal = RoadmapGraphLayout.terminalOf(roadmap(listOf(farm, mid, build), edges))

        assertEquals(3, terminal?.projectId)
    }

    // ---- generalisation: the column is bounded -------------------------------------------

    @Test
    fun `the producer column keeps the largest and bundles the rest`() {
        val producers = (1..20).map { producer(it, "Farm $it", it * 1000L) }
        val (top, bundle) = RoadmapGraphLayout.splitProducers(producers)

        assertEquals(RoadmapGraphLayout.TOP_PRODUCERS, top.size)
        assertEquals("Farm 20", top.first().name, "largest first")
        assertNotNull(bundle)
        assertEquals(15, bundle.count)
        assertEquals(producers.sumOf { it.items } - top.sumOf { it.items }, bundle.items)
    }

    @Test
    fun `a handful of producers is not bundled`() {
        val (top, bundle) = RoadmapGraphLayout.splitProducers((1..4).map { producer(it, "Farm $it", 10) })

        assertEquals(4, top.size)
        assertNull(bundle, "a small world should never meet a bundle node")
    }

    // ---- the load-bearing rule: unbuilt never in the column ----------------------------

    @Test
    fun `finished and cancelled projects are not among the farms still to build`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val cancelled = node(2, "Abandoned", ProjectState.SHELVED, layer = 1)
        val active = node(3, "Slime farm", layer = 1)
        val terminal = node(4, "Storage", layer = 2)
        val edges = listOf(
            edge(terminal, farm, "Cobblestone", 100),
            edge(terminal, cancelled, "Nothing", 1),
            edge(terminal, active, "Slimeball", 50),
        )

        val band = RoadmapGraphLayout.unbuiltUpstreamOf(
            roadmap(listOf(farm, cancelled, active, terminal), edges),
            listOf(terminal),
        )

        assertEquals(listOf("Slime farm"), band.map { it.projectName })
    }

    // ---- more than one goal (MCO-563) ------------------------------------------

    /**
     * Forever world's shape, cut down: YAMS and Copper Library, both fed by finished farms,
     * neither by the other. Copper Library used to lose the tie-break and read "Start here".
     */
    private fun twoFinalProjects(): Roadmap {
        val cobble = node(1, "Cobble farm", ProjectState.DONE)
        val trading = node(2, "First trading setup", ProjectState.DONE)
        val yams = node(3, "Storage System YAMS", layer = 1)
        val copper = node(4, "Copper Library", layer = 1)
        return roadmap(
            listOf(cobble, trading, yams, copper),
            listOf(
                edge(yams, cobble, "Cobblestone", 51_575),
                edge(yams, trading, "Glass", 16_509),
                edge(copper, trading, "Glass", 17_376),
            ),
        )
    }

    private val producersOfTwo = listOf(
        RoadmapGraphLayout.Producer(1, "Cobble farm", 51_575, 1, itemsByTerminal = mapOf(3 to 51_575L)),
        RoadmapGraphLayout.Producer(
            2, "First trading setup", 33_885, 2, itemsByTerminal = mapOf(3 to 16_509L, 4 to 17_376L),
        ),
    )

    @Test
    fun `a second project that only consumes is a goal, not a farm to build`() {
        val world = twoFinalProjects()
        val terminals = RoadmapGraphLayout.terminalsOf(world)

        assertEquals(listOf(3, 4), terminals.map { it.projectId }, "largest demand first")
        assertTrue(
            RoadmapGraphLayout.unbuiltUpstreamOf(world, terminals).isEmpty(),
            "nothing is left to build before either of them",
        )

        val graph = assertNotNull(RoadmapGraphLayout.of(world, producersOfTwo, null, stacks = StackSizes.UNKNOWN))
        assertTrue(
            graph.nodes.none {
                it.kind == RoadmapGraphLayout.NodeKind.START || it.kind == RoadmapGraphLayout.NodeKind.SEQUENCE
            },
            "Copper Library is not a step on the way to YAMS",
        )
        val panels = graph.nodes.filter { it.kind == RoadmapGraphLayout.NodeKind.TERMINAL }
        assertEquals(listOf("Storage System YAMS", "Copper Library"), panels.map { it.title })
        assertTrue(panels[1].y >= panels[0].y + panels[0].height, "the second panel sits below the first")
        panels.forEach { assertTrue(it.y + it.height <= graph.height, "${it.title} escapes the bottom") }
    }

    @Test
    fun `each farm draws a line to each goal it feeds, and only those`() {
        val graph = assertNotNull(RoadmapGraphLayout.of(twoFinalProjects(), producersOfTwo, null, stacks = StackSizes.UNKNOWN))

        assertEquals(
            setOf("supply-supply-1-3", "supply-supply-2-3", "supply-supply-2-4"),
            graph.edges.map { it.key }.filter { it.startsWith("supply-") }.toSet(),
            "Cobble farm feeds YAMS alone; First trading setup feeds both",
        )
    }

    @Test
    fun `an unfinished project upstream of one goal is still a farm to build`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val ghast = node(2, "Ghast farm")
        val yams = node(3, "Storage", layer = 1)
        val copper = node(4, "Copper Library", layer = 1)
        val world = roadmap(
            listOf(farm, ghast, yams, copper),
            listOf(
                edge(yams, ghast, "Gunpowder", 5),
                edge(yams, farm, "Cobblestone", 1_000),
                edge(copper, farm, "Cobblestone", 100),
            ),
        )

        assertEquals(
            listOf("Ghast farm"),
            RoadmapGraphLayout.unbuiltUpstreamOf(world, RoadmapGraphLayout.terminalsOf(world)).map { it.projectName },
        )
    }

    @Test
    fun `goals past the cap are counted, not dropped`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val builds = (2..6).map { node(it, "Build $it", layer = 1) }
        val edges = builds.map { edge(it, farm, "Cobblestone", 100L * it.projectId) }

        val graph = assertNotNull(
            RoadmapGraphLayout.of(roadmap(listOf(farm) + builds, edges), listOf(producer(1, "Cobble farm", 2_000)), null, stacks = StackSizes.UNKNOWN)
        )

        val panels = graph.nodes.filter { it.kind == RoadmapGraphLayout.NodeKind.TERMINAL }
        assertEquals(RoadmapGraphLayout.MAX_TERMINALS, panels.count { it.projectId != null })
        assertEquals("+2 more goals", panels.single { it.projectId == null }.title)
        panels.forEach { assertTrue(it.y + it.height <= graph.height, "${it.title} escapes the bottom") }
    }

    @Test
    fun `a world where every sink is finished still draws toward its deepest project`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val build = node(2, "Old storage", ProjectState.DONE, layer = 1)
        val world = roadmap(listOf(farm, build), listOf(edge(build, farm, "Cobblestone", 100)))

        assertEquals(listOf(2), RoadmapGraphLayout.terminalsOf(world).map { it.projectId })
    }

    // ---- goals no farm feeds -------------------------------------------------

    /** Fixture 3b: a castle whose every material is gathered by hand, beside a farm-fed YAMS. */
    @Test
    fun `a project with nothing but hand work is a goal`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val yams = node(2, "Storage System YAMS", layer = 1)
        val castle = node(3, "Deepslate castle")
        val idea = node(4, "Redstone Crafting Area")
        val world = roadmap(listOf(farm, yams, castle, idea), listOf(edge(yams, farm, "Cobblestone", 51_575)))

        val terminals = RoadmapGraphLayout.terminalsOf(world, demand = mapOf(2 to 274_154L, 3 to 23_000L))

        assertEquals(listOf("Storage System YAMS", "Deepslate castle"), terminals.map { it.projectName })
        assertTrue(idea !in terminals, "nothing to gather is not somewhere the world is heading")
    }

    /**
     * Panels are ordered by what the world **already supplies** each of them (MCO-566), and that
     * same order picks the three drawn. Demand is only the tie-break: it says what makes a project
     * final, while supply says which of them the reader can act on today.
     *
     * Forever world's New slime farm is the case that pins it — 100,000 items of hand work and not
     * one farm feeding any of it, so for all its demand it sorts last.
     */
    @Test
    fun `goals are ordered by the supply the world already has for them`() {
        val trading = node(1, "First trading setup", ProjectState.DONE)
        val yams = node(2, "Storage System YAMS", layer = 1)
        val copper = node(3, "Copper Library", layer = 1)
        val slime = node(4, "New slime farm")
        val world = roadmap(
            listOf(trading, yams, copper, slime),
            listOf(edge(yams, trading, "Glass", 16_509), edge(copper, trading, "Glass", 17_376)),
        )

        val terminals = RoadmapGraphLayout.terminalsOf(
            world,
            demand = mapOf(2 to 274_154L, 3 to 63_199L, 4 to 100_000L),
        )

        assertEquals(
            listOf("Copper Library", "Storage System YAMS", "New slime farm"),
            terminals.map { it.projectName },
            "the Library's 17,376 of standing supply edges out YAMS's 16,509, for all YAMS's demand",
        )
    }

    @Test
    fun `a world with no supply lines has no graph, whatever is left to gather`() {
        val castle = node(1, "Deepslate castle")

        assertTrue(RoadmapGraphLayout.terminalsOf(roadmap(listOf(castle), emptyList()), mapOf(1 to 23_000L)).isEmpty())
    }

    // ---- destination groups and intake rails (MCO-566) ---------------------------------

    /** Fixture 2b's shape, cut down: one farm feeding YAMS alone, one feeding both panels. */
    private fun twoPanelWorld(): Roadmap {
        val moss = node(1, "Moss farm", ProjectState.DONE)
        val trading = node(2, "First trading setup", ProjectState.DONE)
        val yams = node(3, "Storage System YAMS", layer = 1)
        val copper = node(4, "Copper Library", layer = 1)
        return roadmap(
            listOf(moss, trading, yams, copper),
            listOf(
                edge(yams, moss, "Moss Block", 2_887),
                edge(yams, trading, "Glass", 16_728),
                edge(copper, trading, "Glass", 17_760),
            ),
        )
    }

    private val twoPanelProducers = listOf(
        RoadmapGraphLayout.Producer(1, "Moss farm", 2_887, 1, itemsByTerminal = mapOf(3 to 2_887L)),
        RoadmapGraphLayout.Producer(
            2, "First trading setup", 34_488, 2, itemsByTerminal = mapOf(3 to 16_728L, 4 to 17_760L),
        ),
    )

    @Test
    fun `the column runs one group per panel, then the farms that feed more than one`() {
        val world = twoPanelWorld()
        val drawn = RoadmapGraphLayout.terminalsOf(world)
        val groups = RoadmapGraphLayout.groupByDestination(twoPanelProducers, drawn)

        // No farm feeds Copper Library (4) alone, so it gets no run: its rail already says so.
        assertEquals(listOf(3, null), groups.map { it.terminalId }, "panel runs in panel order, shared last")
        assertEquals(listOf("Moss farm"), groups[0].producers.map { it.name })
        assertEquals("Feeds Storage System YAMS only", groups[0].header)
        // The numbers live in the note: both in the header ran past the column and truncated.
        assertEquals("1 farm · 2,887 items", groups[0].note)
        assertEquals(listOf("First trading setup"), groups[1].producers.map { it.name })
        assertEquals("Feeds more than one", groups[1].header)
    }

    @Test
    fun `every rope lands on a rail, and each panel takes one arrow`() {
        val hand = RoadmapGraphLayout.HandGathered(
            60_000, 40, null, itemsByTerminal = mapOf(3 to 40_000L, 4 to 20_000L),
        )

        val graph = assertNotNull(RoadmapGraphLayout.of(twoPanelWorld(), twoPanelProducers, hand, stacks = StackSizes.UNKNOWN))

        assertEquals(2, graph.rails.size)
        val yamsRail = graph.rails.single { it.key == "rail-3" }
        assertEquals(3, yamsRail.dots.size, "moss, trading and the hand node all feed YAMS")
        assertEquals("3 suppliers", yamsRail.label, "what you gather by hand is intake too")

        val ropes = graph.edges.filter { it.key.startsWith("supply-") }
        assertEquals(5, ropes.size, "three into YAMS, two into the Library")
        assertTrue(ropes.none { it.marker }, "a rope ends on a dot; the rail carries the arrowhead")
        assertEquals(2, graph.edges.count { it.key.endsWith("-arrow") }, "one arrow per panel, not seven")
    }

    @Test
    fun `a split line puts the amount first and the goal name after it`() {
        val hand = RoadmapGraphLayout.HandGathered(
            60_000, 40, null, itemsByTerminal = mapOf(3 to 40_000L, 4 to 20_000L),
        )

        val graph = assertNotNull(RoadmapGraphLayout.of(twoPanelWorld(), twoPanelProducers, hand, stacks = StackSizes.UNKNOWN))

        // The node truncates at its end, so the amount leads and the name is what a long one costs.
        val split = graph.nodes.single { it.key == "hand" }.subLines.filter { it.amount != null }
        assertEquals(listOf("40,000" to "Storage System YAMS", "20,000" to "Copper Library"), split.map { it.amount to it.text })
    }

    @Test
    fun `a producing cell labels both its numbers`() {
        assertEquals("1,234 items · 3 lines", RoadmapGraphLayout.producingMeta(1_234, 3))
        assertEquals("80 items · 1 line", RoadmapGraphLayout.producingMeta(80, 1))
    }

    /** Fixture 3b: the castle no farm feeds still gets a panel, and its rail says so. */
    @Test
    fun `a panel no farm feeds is labelled, and still takes what you gather by hand`() {
        val farm = node(1, "Cobble farm", ProjectState.DONE)
        val yams = node(2, "Storage System YAMS", layer = 1)
        val castle = node(3, "Deepslate castle")
        val world = roadmap(listOf(farm, yams, castle), listOf(edge(yams, farm, "Cobblestone", 51_575)))
        val hand = RoadmapGraphLayout.HandGathered(
            83_000, 60, null, itemsByTerminal = mapOf(2 to 60_000L, 3 to 23_000L),
        )
        val producers = listOf(
            RoadmapGraphLayout.Producer(1, "Cobble farm", 51_575, 1, itemsByTerminal = mapOf(2 to 51_575L)),
        )

        val graph = assertNotNull(
            RoadmapGraphLayout.of(world, producers, hand, demand = mapOf(2 to 274_154L, 3 to 23_000L), stacks = StackSizes.UNKNOWN)
        )

        val castleRail = graph.rails.single { it.key == "rail-3" }
        assertEquals("No farm feeds it", castleRail.label)
        assertEquals(1, castleRail.dots.size, "what you gather by hand still arrives")
        assertNotNull(castleRail.arrowY)
    }

    @Test
    fun `rank spreads the rope widths where the log scale flattened them`() {
        assertEquals(4.5, RoadmapGraphLayout.rankedWidth(0, 4))
        assertEquals(1.0, RoadmapGraphLayout.rankedWidth(3, 4))
        assertEquals(4.5, RoadmapGraphLayout.rankedWidth(0, 1), "a lone supplier draws at full weight")

        // The two quantities that motivated the change: Witch hut farm sends 84,193 to one panel
        // and 983 to another, and the log scale drew them at nearly the same width.
        val flattened = RoadmapGraphLayout.strokeWidthFor(84_193) - RoadmapGraphLayout.strokeWidthFor(983)
        assertTrue(flattened < 1.4, "the old scale separated them by only $flattened")
        assertEquals(3.5, RoadmapGraphLayout.rankedWidth(0, 2) - RoadmapGraphLayout.rankedWidth(1, 2))
    }

    // ---- edge weight -------------------------------------------------------------------

    @Test
    fun `stroke width is logarithmic and clamped`() {
        val hairline = RoadmapGraphLayout.strokeWidthFor(1)
        val small = RoadmapGraphLayout.strokeWidthFor(100)
        val big = RoadmapGraphLayout.strokeWidthFor(74_557)
        val absurd = RoadmapGraphLayout.strokeWidthFor(50_000_000)

        assertEquals(1.0, hairline)
        assertTrue(small in 1.0..4.5)
        assertTrue(big > small, "74,557 must read heavier than 100")
        assertEquals(4.5, absurd, "clamped, so one giant edge cannot swamp the panel")
        // Five orders of magnitude must not become five times the stroke.
        assertTrue(big / small < 3.0)
    }

    @Test
    fun `an edge with no quantity is a hairline, not an error`() {
        assertEquals(1.0, RoadmapGraphLayout.strokeWidthFor(null))
    }

    // ---- geometry stays inside the panel ------------------------------------------------

    @Test
    fun `a full column keeps every node and arrowhead inside the panel`() {
        val terminal = node(99, "Storage", layer = 2)
        val farms = (1..12).map { node(it, "Farm $it", ProjectState.DONE) }
        val edges = farms.map { edge(terminal, it, "Thing", 5_000) }
        val producers = farms.map { producer(it.projectId, it.projectName, 5_000) }
        val hand = RoadmapGraphLayout.HandGathered(57_336, 94, "Oak Log + Ice = 84%")

        val graph = RoadmapGraphLayout.of(roadmap(farms + terminal, edges), producers, hand, stacks = StackSizes.UNKNOWN)
        assertNotNull(graph)

        graph.nodes.forEach {
            assertTrue(it.x >= 0 && it.x + it.width <= graph.width, "${it.title} escapes sideways")
            assertTrue(it.y + it.height <= graph.height, "${it.title} escapes the bottom")
        }
        // The by-hand node is always last in the column and always dashed.
        val column = graph.nodes.filter { it.x == 0 }
        assertEquals(RoadmapGraphLayout.NodeKind.HAND, column.last().kind)
    }

    /**
     * The mobile fallback drops absolute positioning and reads document order, so a group
     * header has to know which nodes it introduces — emitting all headers first put both of
     * them above the producers, with the by-hand caption nowhere near the by-hand node.
     */
    @Test
    fun `every group header names the nodes it introduces`() {
        val terminal = node(99, "Storage", layer = 2)
        val farms = (1..3).map { node(it, "Farm $it", ProjectState.DONE) }
        val edges = farms.map { edge(terminal, it, "Thing", 500) }
        val producers = farms.map { producer(it.projectId, it.projectName, 500) }
        val hand = RoadmapGraphLayout.HandGathered(1_000, 12, null)

        val graph = RoadmapGraphLayout.of(roadmap(farms + terminal, edges), producers, hand, stacks = StackSizes.UNKNOWN)
        assertNotNull(graph)

        assertTrue(graph.groups.isNotEmpty())
        val keys = graph.groups.map { it.key }
        assertEquals(keys.size, keys.distinct().size, "two headers share a key")

        // Every column node sits under exactly one header, so none is orphaned when the mobile
        // fallback drops absolute positioning and reads document order.
        graph.nodes
            .filter {
                it.kind == RoadmapGraphLayout.NodeKind.SUPPLY ||
                    it.kind == RoadmapGraphLayout.NodeKind.BUNDLE ||
                    it.kind == RoadmapGraphLayout.NodeKind.HAND
            }
            .forEach { node ->
                assertEquals(
                    1,
                    graph.groups.count { it.key == node.group },
                    "'${node.title}' must sit under exactly one header",
                )
            }
    }

    @Test
    fun `labels that would land behind a node are dropped rather than clipped`() {
        val covered = RoadmapGraphLayout.GraphNode(
            key = "n", kind = RoadmapGraphLayout.NodeKind.SUPPLY, projectId = 1,
            title = "Farm", subLines = emptyList(), x = 0, y = 0, width = 216, height = 56,
        )
        val hidden = RoadmapGraphLayout.GraphEdge(
            key = "e", path = "M 0 0", strokeWidth = 1.0, dashed = false,
            label = RoadmapGraphLayout.EdgeLabel("behind the node", x = 10, y = 30, anchor = "start"),
        )
        val visible = hidden.copy(
            key = "e2",
            label = RoadmapGraphLayout.EdgeLabel("in open canvas", x = 600, y = 400, anchor = "start"),
        )

        val result = RoadmapGraphLayout.dropCollidingLabels(listOf(hidden, visible), listOf(covered))

        assertNull(result.first { it.key == "e" }.label)
        assertNotNull(result.first { it.key == "e2" }.label)
    }
}
