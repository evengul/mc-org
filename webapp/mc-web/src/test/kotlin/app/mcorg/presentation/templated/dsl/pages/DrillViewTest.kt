package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.TagAssumption
import app.mcorg.engine.plan.TargetTree
import app.mcorg.domain.model.project.Project
import app.mcorg.pipeline.resources.synthesizeTagNode
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import app.mcorg.domain.model.project.ProjectState
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [drillChainFragment], [drillNotFoundFragment], and [nodePickerFragment].
 *
 * Verifies:
 * - The fragment wraps in #project-content for HTMX outerHTML swap
 * - Back-to-plan button targets the list lens
 * - Depth indentation via chain-node--depth-N classes
 * - Forced (1-way) nodes render a "· 1 way" label and no chip
 * - Multi-source nodes render a ⇄ chip wired to the sources endpoint
 * - OPEN_TAG nodes render a ⇄ chip
 * - The chip links to the /sources?node= endpoint
 * - A picker slot div is emitted for chip nodes
 * - nodePickerFragment: source picker renders options with hx-post to /pin
 * - nodePickerFragment: tag picker renders members with hx-post to /tag
 * - nodePickerFragment: selected option has picker-opt--sel
 * - nodePickerFragment: >30 cap shows "Showing 30 of N" note
 * - nodePickerFragment: clear control appears when override is active
 * - Fallback fragment renders gracefully with a callout
 */
class DrillViewTest {

    private val mine = SourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/iron_ore.json")
    private val craft = SourceNode(ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPED, "iron_pickaxe.json")
    private val smelt = SourceNode(ResourceSource.SourceType.RecipeTypes.SMELTING, "smelting/iron_ingot.json")

    private fun item(id: String, name: String) = Item("minecraft:$id", name)

    private fun testProject(worldId: Int = 1, projectId: Int = 2) = Project(
        id = projectId,
        worldId = worldId,
        name = "Test Project",
        description = "",
        state = ProjectState.OPEN,
        location = null,
        tasksTotal = 0,
        tasksCompleted = 0,
        importedFromIdea = null,
        createdAt = ZonedDateTime.now(),
        updatedAt = ZonedDateTime.now()
    )

    /** Build a tiny ItemSourceGraph with two sources for iron ingot. */
    private fun ironGraph(): ItemSourceGraph {
        val ironIngot = item("iron_ingot", "Iron Ingot")
        val ironOre = item("iron_ore", "Iron Ore")
        val builder = ItemSourceGraph.builder()

        val mineSource = builder.addSourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/iron_ore.json")
        builder.addSourceToItemEdge(mineSource, builder.addItemNode(ironIngot))
        builder.addSourceToItemEdge(mineSource, builder.addItemNode(ironOre))

        val smeltSource = builder.addSourceNode(ResourceSource.SourceType.RecipeTypes.SMELTING, "smelting/iron_ingot.json")
        builder.addSourceToItemEdge(smeltSource, builder.addItemNode(ironIngot))
        builder.addItemToSourceEdge(builder.addItemNode(ironOre), smeltSource)

        return builder.build()
    }

    // -------------------------------------------------------------------------
    // Fragment structure
    // -------------------------------------------------------------------------

    @Test
    fun `fragment wraps in project-content div for outerHTML swap`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertTrue(html.contains("id=\"project-content\""),
            "Expected id='project-content' in: $html")
    }

    @Test
    fun `heading is an h2 naming the chain with one muted sentence and no glyph labels`() {
        val tree = TargetTree(
            item = item("hopper", "Hopper (Block)"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, """<h2 class="drill-intro__title">Hopper chain</h2>""")
        assertContains(html, "As if you gathered Hopper on its own. Press ⇄ on a step to choose another source.")
        assertFalse(html.contains("&lt; Back") || html.contains("< Back"), "No < glyph: $html")
        assertFalse(html.contains("(Block)"), "Kind suffix stays out of the heading")
    }

    @Test
    fun `fragment contains back-to-plan button linking to list lens fragment`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val html = drillChainFragment(testProject(worldId = 3, projectId = 7), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "detail-content?lens=list")
        assertContains(html, "Back to the plan")
    }

    @Test
    fun `target item name appears in section label`() {
        val tree = TargetTree(
            item = item("iron_pickaxe", "Iron Pickaxe"),
            quantityIfAlone = 2,
            craftsIfAlone = 2,
            status = PlanNodeStatus.RESOLVED,
            source = craft,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "Iron Pickaxe")
        assertContains(html, "chain")
    }

    // -------------------------------------------------------------------------
    // Depth indentation
    // -------------------------------------------------------------------------

    @Test
    fun `root node has depth-0 class and child has depth-1 class`() {
        val child = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val root = TargetTree(
            item = item("iron_pickaxe", "Iron Pickaxe"),
            quantityIfAlone = 2,
            craftsIfAlone = 2,
            status = PlanNodeStatus.RESOLVED,
            source = craft,
            children = listOf(child),
        )
        val html = drillChainFragment(testProject(), root, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "chain-node--depth-0")
        assertContains(html, "chain-node--depth-1")
    }

    @Test
    fun `nodes deeper than 4 cap at depth-4`() {
        fun deepTree(depth: Int): TargetTree {
            return if (depth == 0) {
                TargetTree(
                    item = item("leaf", "Leaf"),
                    quantityIfAlone = 1,
                    craftsIfAlone = 1,
                    status = PlanNodeStatus.RAW_GATHER,
                    source = mine,
                )
            } else {
                TargetTree(
                    item = item("node_$depth", "Node $depth"),
                    quantityIfAlone = 1L,
                    craftsIfAlone = 1L,
                    status = PlanNodeStatus.RESOLVED,
                    source = craft,
                    children = listOf(deepTree(depth - 1)),
                )
            }
        }

        val root = deepTree(6) // 7 levels deep
        val html = drillChainFragment(testProject(), root, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "chain-node--depth-4") // capped at 4
        assertFalse(html.contains("chain-node--depth-5"), "Depth should cap at 4 but got depth-5 in: $html")
    }

    // -------------------------------------------------------------------------
    // 1-way (forced) nodes
    // -------------------------------------------------------------------------

    @Test
    fun `forced node (1 candidate) renders 1 way label and no chip`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        // 1 candidate → forced
        val candidateCounts = mapOf("minecraft:iron_ingot" to 1)
        val html = drillChainFragment(testProject(), tree, candidateCounts, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "1 way")
        assertFalse(html.contains("class=\"chip\""), "Should not render chip for forced node, but got: $html")
    }

    @Test
    fun `node with 0 candidates renders 1 way label`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val candidateCounts = mapOf("minecraft:iron_ingot" to 0)
        val html = drillChainFragment(testProject(), tree, candidateCounts, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "1 way")
    }

    // -------------------------------------------------------------------------
    // Multi-source nodes (⇄ chip)
    // -------------------------------------------------------------------------

    @Test
    fun `multi-source node (2+ candidates) renders chip with source name`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        // 3 candidates → multi-source chip
        val candidateCounts = mapOf("minecraft:iron_ingot" to 3)
        val html = drillChainFragment(testProject(), tree, candidateCounts, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "class=\"chip\"")
        assertContains(html, "⇄")
        assertFalse(html.contains("1 way"), "Should not show '1 way' for multi-source node, got: $html")
    }

    @Test
    fun `multi-source node chip contains current source method name`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine, // mine = BLOCK → sourceName() = "Break block · Iron ore"
        )
        val candidateCounts = mapOf("minecraft:iron_ingot" to 2)
        val html = drillChainFragment(testProject(), tree, candidateCounts, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "⇄")
        // The chip label comes from sourceName(): method plus the block broken
        assertContains(html, "⇄ Break block · Iron ore")
    }

    @Test
    fun `multi-source chip has hx-get wired to sources endpoint`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val candidateCounts = mapOf("minecraft:iron_ingot" to 2)
        val html = drillChainFragment(testProject(worldId = 5, projectId = 9), tree, candidateCounts, stackSizes = StackSizes.UNKNOWN)

        // Chip must hx-get the /sources endpoint
        assertContains(html, "/sources?node=")
        assertContains(html, "hx-get")
    }

    @Test
    fun `multi-source chip has a picker slot div with correct id`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val candidateCounts = mapOf("minecraft:iron_ingot" to 2)
        val html = drillChainFragment(testProject(), tree, candidateCounts, stackSizes = StackSizes.UNKNOWN)

        // Picker slot id = "picker-{slug}" where slug = id with every non-alphanumeric → '-'
        // (so "minecraft:iron_ingot" → "minecraft-iron-ingot"; also neutralises '#' in tag ids).
        assertContains(html, "picker-minecraft-iron-ingot")
    }

    @Test
    fun `drillChainContent renders the chain body without the project-content wrapper`() {
        // This is the body shared with the full page shell for ?drill= deep-links.
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val html = createHTML().div {
            drillChainContent(testProject(worldId = 3, projectId = 7), tree, mapOf("minecraft:iron_ingot" to 1), stackSizes = StackSizes.UNKNOWN)
        }

        assertContains(html, "drill-chain")
        assertContains(html, "Back to the plan")
        assertContains(html, "Iron Ingot")
        // Back-to-plan returns to the list lens of this project.
        assertContains(html, "/worlds/3/projects/7?lens=list")
    }

    @Test
    fun `drill marks the highlighted node as current and shows ingredient hints`() {
        val tree = TargetTree(
            item = item("hopper", "Hopper"),
            quantityIfAlone = 40,
            craftsIfAlone = 40,
            status = PlanNodeStatus.RESOLVED,
            source = craft,
            children = listOf(
                TargetTree(item("iron_ingot", "Iron Ingot"), 200, 200, PlanNodeStatus.RAW_GATHER, mine),
            ),
        )
        val html = drillChainFragment(
            testProject(), tree,
            candidateCounts = mapOf("minecraft:iron_ingot" to 1),
            nodeIngredients = mapOf("minecraft:hopper" to "1 Chest + 5 Iron Ingot"),
            highlightItemId = "minecraft:iron_ingot",
        stackSizes = StackSizes.UNKNOWN,
)

        assertContains(html, "chain-node--current")
        assertContains(html, "1 Chest + 5 Iron Ingot") // ingredient hint rendered
    }

    // -------------------------------------------------------------------------
    // OPEN_TAG nodes (⇄ chip — choose a material)
    // -------------------------------------------------------------------------

    @Test
    fun `OPEN_TAG node renders chip that offers to choose a material`() {
        val tree = TargetTree(
            item = item("planks", "Any Planks"),
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "class=\"chip\"")
        assertContains(html, "⇄ Choose material")
        assertFalse(html.contains("variant", ignoreCase = true), "\"variant\" is our word, not the player's (MCO-504)")
    }

    @Test
    fun `OPEN_TAG chip has hx-get wired to sources endpoint`() {
        val tree = TargetTree(
            item = item("planks", "Any Planks"),
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )
        val html = drillChainFragment(testProject(worldId = 3, projectId = 8), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "hx-get")
        assertContains(html, "/sources?node=")
    }

    // -------------------------------------------------------------------------
    // SUPPLIED / BLOCKED nodes
    // -------------------------------------------------------------------------

    @Test
    fun `SUPPLIED node renders supply label with no chip`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.SUPPLIED,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "Supplied")
        assertFalse(html.contains("class=\"chip\""), "SUPPLIED node should not have a chip, got: $html")
    }

    @Test
    fun `BLOCKED node renders blocked label with no chip`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.BLOCKED,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "Blocked")
        assertFalse(html.contains("class=\"chip\""), "BLOCKED node should not have a chip, got: $html")
    }

    // -------------------------------------------------------------------------
    // Quantity
    // -------------------------------------------------------------------------

    @Test
    fun `quantityIfAlone appears in node row`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 1728,
            craftsIfAlone = 1728,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, """<span class="quantity__n">1,728</span>""")
    }

    @Test
    fun `a node's count is exact, in boxes and stacks, when the stack size is known`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 51_527,
            craftsIfAlone = 51_527,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val html = drillChainFragment(
            testProject(), tree, emptyMap(), stackSizes = StackSizes(mapOf("minecraft:iron_ingot" to 64)),
        )
        val qty = Regex("""<span class="quantity chain-node__qty">(.*?</span>)</span>""").find(html)?.groupValues?.get(1)
            ?.replace(Regex("<[^>]+>"), "")

        assertEquals("29sb 22st 7", qty, html)
    }

    // -------------------------------------------------------------------------
    // Fallback fragment
    // -------------------------------------------------------------------------

    @Test
    fun `drillNotFoundFragment renders project-content with callout and back button`() {
        val html = drillNotFoundFragment(testProject(worldId = 5, projectId = 10), "Item not found in plan.")

        assertTrue(html.contains("id=\"project-content\""),
            "Expected id='project-content' in fallback: $html")
        assertContains(html, "Back to the plan")
        assertContains(html, "callout")
        assertContains(html, "Item not found in plan.")
    }

    // -------------------------------------------------------------------------
    // nodePickerFragment — source picker
    // -------------------------------------------------------------------------

    @Test
    fun `source picker renders options with hx-post to pin endpoint`() {
        val ironIngotItem = item("iron_ingot", "Iron Ingot")
        val node = TargetTree(
            item = ironIngotItem,
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = graph,
            activeSourceKey = null,
            activeMemberId = null,
        )

        // "Choose source" label
        assertContains(html, "Choose source")
        // hx-post to /pin endpoint
        assertContains(html, "hx-post")
        assertContains(html, "/pin")
        // contains source names from graph
        assertContains(html, "Break block")
    }

    @Test
    fun `source picker marks active source as selected`() {
        val ironIngotItem = item("iron_ingot", "Iron Ingot")
        val node = TargetTree(
            item = ironIngotItem,
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()
        val activeKey = mine.getKey() // "minecraft:block:blocks/iron_ore.json"

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = graph,
            activeSourceKey = activeKey,
            activeMemberId = null,
        )

        // Selected option has the --sel modifier class
        assertContains(html, "picker-opt--sel")
    }

    @Test
    fun `source picker marks the top-ranked candidate with quickest star`() {
        val node = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = ironGraph(),
            activeSourceKey = null,
            activeMemberId = null,
        )

        // Exactly the rank-0 candidate carries the marker.
        assertContains(html, "quickest ★")
    }

    @Test
    fun `source picker labels recipe sources by their ingredients`() {
        // smeltSource consumes iron_ore (an ItemToSource edge in ironGraph), so its option
        // is named "from Iron Ore" rather than the indistinguishable bare "Smelting".
        val node = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = ironGraph(),
            activeSourceKey = null,
            activeMemberId = null,
        )

        assertContains(html, "from Iron Ore")
    }

    @Test
    fun `picker threads origin=list into option posts and clear url`() {
        val node = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = ironGraph(),
            activeSourceKey = mine.getKey(), // forces the clear control to render
            activeMemberId = null,
            origin = "list",
        )

        // hx-vals JSON quotes are HTML-escaped to &quot; in the rendered attribute.
        assertContains(html, "origin&quot;:&quot;list&quot;") // carried in the pin hx-vals
        assertContains(html, "origin=list")                  // carried on the clear url
    }

    @Test
    fun `picker omits origin when not provided`() {
        val node = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = ironGraph(),
            activeSourceKey = null,
            activeMemberId = null,
        )

        assertFalse(html.contains("origin"), "origin should be absent for drill-origin pickers")
    }

    @Test
    fun `source picker names chest-loot sources by their loot table, not a bare Chest`() {
        // Two chest-loot sources for iron ingot — distinguishable by their loot-table file.
        val ironIngot = item("iron_ingot", "Iron Ingot")
        val builder = ItemSourceGraph.builder()
        val ingotNode = builder.addItemNode(ironIngot)
        listOf("chests/simple_dungeon.json", "chests/ancient_city.json").forEach { file ->
            val src = builder.addSourceNode(ResourceSource.SourceType.LootTypes.CHEST, file)
            builder.addSourceToItemEdge(src, ingotNode)
        }
        val graph = builder.build()

        val node = TargetTree(ironIngot, 200, 200, PlanNodeStatus.RESOLVED, mine)
        val html = nodePickerFragment(
            worldId = 1, projectId = 2, targetItemId = "minecraft:iron_ingot",
            node = node, graph = graph, activeSourceKey = null, activeMemberId = null,
        )

        assertContains(html, "Simple dungeon")
        assertContains(html, "Ancient city")
    }

    @Test
    fun `lootTableName names loot sources by their file and ignores non-loot`() {
        val chest = SourceNode(ResourceSource.SourceType.LootTypes.CHEST, "chests/desert_pyramid.json")
        assertEquals("Desert pyramid", lootTableName(chest))
        assertNull(lootTableName(mine), "block source already named by sourceName()")
        assertNull(lootTableName(craft), "recipe carries ingredients, not a loot table")
    }

    @Test
    fun `source picker shows clear button when override is active`() {
        val ironIngotItem = item("iron_ingot", "Iron Ingot")
        val node = TargetTree(
            item = ironIngotItem,
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = graph,
            activeSourceKey = mine.getKey(),
            activeMemberId = null,
        )

        assertContains(html, "Clear override")
        assertContains(html, "/override")
        assertContains(html, "hx-delete")
    }

    @Test
    fun `source picker does not show clear button when no override is active`() {
        val ironIngotItem = item("iron_ingot", "Iron Ingot")
        val node = TargetTree(
            item = ironIngotItem,
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = graph,
            activeSourceKey = null,
            activeMemberId = null,
        )

        assertFalse(html.contains("Clear override"), "Clear button should not appear when no override active")
    }

    @Test
    fun `source picker with empty graph shows no-sources message`() {
        val ironIngotItem = item("iron_ingot", "Iron Ingot")
        val node = TargetTree(
            item = ironIngotItem,
            quantityIfAlone = 200,
            craftsIfAlone = 200,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        // No graph (null) → no candidates
        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = null,
            activeSourceKey = null,
            activeMemberId = null,
        )

        assertContains(html, "No sources available")
    }

    @Test
    fun `source picker with more than 30 candidates shows truncation note`() {
        // Build a graph with 35 sources for one item
        val ironIngotItem = item("iron_ingot", "Iron Ingot")
        val builder = ItemSourceGraph.builder()
        val itemNode = builder.addItemNode(ironIngotItem)
        for (i in 1..35) {
            val src = builder.addSourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/ore_$i.json")
            builder.addSourceToItemEdge(src, itemNode)
        }
        val graph = builder.build()

        val node = TargetTree(
            item = ironIngotItem,
            quantityIfAlone = 100,
            craftsIfAlone = 100,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:iron_ingot",
            node = node,
            graph = graph,
            activeSourceKey = null,
            activeMemberId = null,
        )

        // Truncation note present, with a search box for high fan-out
        assertContains(html, "Showing 30 of 35")
        assertContains(html, "search to narrow")
        assertContains(html, "picker-search")
    }

    // -------------------------------------------------------------------------
    // nodePickerFragment — tag member picker
    // -------------------------------------------------------------------------

    @Test
    fun `tag picker renders member options with hx-post to tag endpoint`() {
        val oakPlanks = Item("minecraft:oak_planks", "Oak Planks")
        val sprucePlanks = Item("minecraft:spruce_planks", "Spruce Planks")
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(oakPlanks, sprucePlanks))

        val node = TargetTree(
            item = tag,
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:chest",
            node = node,
            graph = null,
            activeSourceKey = null,
            activeMemberId = null,
        )

        assertContains(html, "Which should the plan use in recipes?")
        assertContains(html, "hx-post")
        assertContains(html, "/tag")
        assertContains(html, "Oak Planks")
        assertContains(html, "Spruce Planks")
    }

    /**
     * MCO-504: the picker said "Pick a variant". "Variant" is ours — the reader is choosing a
     * material — and an instruction to pick does not say what the pick decides.
     */
    @Test
    fun `tag picker asks the question in a player's words, never 'variant'`() {
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", emptyList())
        val node = TargetTree(
            item = tag, quantityIfAlone = 320, craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG, source = null,
        )

        val empty = nodePickerFragment(1, 2, "minecraft:chest", node, null, null, null)
        val unmatched = nodePickerFragment(
            1, 2, "minecraft:chest",
            node.copy(item = MinecraftTag("#minecraft:planks", "Any Planks", listOf(Item("minecraft:oak_planks", "Oak Planks")))),
            null, null, null, query = "birch",
        )

        for (html in listOf(empty, unmatched)) {
            // Set as a sentence, not as an all-caps section label.
            assertContains(html, """<p class="picker__question">Which should the plan use in recipes?</p>""")
            assertFalse(html.contains("variant", ignoreCase = true), "\"variant\" is our word, not the player's: $html")
        }
    }

    /**
     * Opened from a Needs attention row, the picker lands directly under a row that has just
     * asked the question, so asking it again would say the same sentence twice in two lines.
     * That entry point is the only one that passes origin=list.
     */
    @Test
    fun `tag picker opened under a Needs attention row does not repeat the row's question`() {
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(Item("minecraft:oak_planks", "Oak Planks")))
        val node = TargetTree(
            item = tag, quantityIfAlone = 320, craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG, source = null,
        )

        val html = nodePickerFragment(1, 2, "minecraft:chest", node, null, null, null, origin = "list")

        assertFalse(html.contains("Which should the plan use in recipes?"))
        assertContains(html, "Oak Planks")
    }

    /**
     * The "use this wood everywhere" box had one fixed id for every picker, on the assumption
     * that only one is open at a time. Needs attention opens its top question on arrival
     * (MCO-504), so a Choose on a second wood question puts two on the page — and then the
     * second picker's options read the *first* box (`hx-include` takes the first match), and its
     * label toggles the first box too. Unticking it in the picker you are using did nothing.
     */
    @Test
    fun `two open wood pickers each read their own world-wood box`() {
        val oak = Item("minecraft:oak_planks", "Oak Planks")
        val spruce = Item("minecraft:spruce_planks", "Spruce Planks")
        fun woodPicker(tagId: String) = nodePickerFragment(
            1, 2, "minecraft:chest",
            TargetTree(
                item = MinecraftTag(tagId, "Any", listOf(oak, spruce)), quantityIfAlone = 1, craftsIfAlone = 1,
                status = PlanNodeStatus.OPEN_TAG, source = null,
            ),
            null, null, null, origin = "list", offerWorldWood = true,
        )
        val page = woodPicker("#minecraft:planks") + woodPicker("#minecraft:wooden_slabs")

        val boxIds = Regex("""<input[^>]*name="setWorldWood"[^>]*id="([^"]+)"|<input[^>]*id="([^"]+)"[^>]*name="setWorldWood"""")
            .findAll(page).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
        assertEquals(2, boxIds.size, page)
        assertEquals(2, boxIds.toSet().size, "each picker needs its own box: $boxIds")

        for ((picker, boxId) in listOf(woodPicker("#minecraft:planks"), woodPicker("#minecraft:wooden_slabs")).zip(boxIds)) {
            assertContains(picker, "for=\"$boxId\"")
            val includes = Regex("""hx-include="#([^"]+)"""").findAll(picker).map { it.groupValues[1] }.toSet()
            assertEquals(setOf(boxId), includes, "options include their own picker's box")
        }
    }

    @Test
    fun `tag picker marks active member as selected`() {
        val oakPlanks = Item("minecraft:oak_planks", "Oak Planks")
        val sprucePlanks = Item("minecraft:spruce_planks", "Spruce Planks")
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(oakPlanks, sprucePlanks))

        val node = TargetTree(
            item = tag,
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:chest",
            node = node,
            graph = null,
            activeSourceKey = null,
            activeMemberId = "minecraft:oak_planks",
        )

        assertContains(html, "picker-opt--sel")
        assertContains(html, "selected")
    }

    @Test
    fun `tag picker with more than 30 members shows truncation note`() {
        val members = (1..35).map { Item("minecraft:planks_$it", "Planks $it") }
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", members)

        val node = TargetTree(
            item = tag,
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:chest",
            node = node,
            graph = null,
            activeSourceKey = null,
            activeMemberId = null,
        )

        assertContains(html, "Showing 30 of 35")
    }

    @Test
    fun `tag picker shows clear button when member override is active`() {
        val oakPlanks = Item("minecraft:oak_planks", "Oak Planks")
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(oakPlanks))

        val node = TargetTree(
            item = tag,
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:chest",
            node = node,
            graph = null,
            activeSourceKey = null,
            activeMemberId = "minecraft:oak_planks",
        )

        assertContains(html, "Clear override")
        assertContains(html, "hx-delete")
        assertContains(html, "/override")
    }

    // -------------------------------------------------------------------------
    // activeChoicesPanel — "Your choices" panel
    // -------------------------------------------------------------------------

    /** Builds a graph containing a MinecraftTag "#minecraft:planks" with two members. */
    private fun planksTagGraph(): ItemSourceGraph {
        val oakPlanks = Item("minecraft:oak_planks", "Oak Planks")
        val sprucePlanks = Item("minecraft:spruce_planks", "Spruce Planks")
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(oakPlanks, sprucePlanks))
        val builder = ItemSourceGraph.builder()
        builder.addItemNode(tag)
        return builder.build()
    }

    @Test
    fun `active choices panel is absent when there are no overrides`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )
        val html = drillChainFragment(testProject(), tree, emptyMap(), overrides = PlanOverrides.NONE, stackSizes = StackSizes.UNKNOWN)

        assertFalse(html.contains("active-choices"), "Panel should not render when no overrides: $html")
    }

    @Test
    fun `active choices panel lists a choice answered for you, editable but not clearable`() {
        // MCO-699: an "Answered for you" link lands here, and this row is how the player changes
        // the answer — the member node's own ⇄ opens that item's sources, not the tag's members.
        val tree = TargetTree(
            item = item("oak_planks", "Oak Planks"),
            quantityIfAlone = 4,
            craftsIfAlone = 1,
            status = PlanNodeStatus.RAW_GATHER,
        )
        val assumed = TagAssumption("#minecraft:planks", "Any Planks", "minecraft:oak_planks", "Oak Planks", 0.0001)

        val html = drillChainFragment(testProject(), tree, emptyMap(), graph = planksTagGraph(), assumptions = listOf(assumed), stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "active-choices")
        assertContains(html, "Any Planks: Oak Planks")
        assertContains(html, "answered for you")
        assertContains(html, "/sources?node=%23minecraft%3Aplanks")
        assertContains(html, "Edit")
        // There is no override to delete — Clear would send a DELETE for a row that does not exist.
        assertFalse(html.contains("Clear"), "An assumption has nothing to clear: $html")
        assertFalse(html.contains("#minecraft:"), "No raw tag id in user-facing copy: $html")
    }

    @Test
    fun `active choices panel renders a row for a source pin override`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()
        val sourceKey = mine.getKey()
        val overrides = PlanOverrides(sourceByItem = mapOf("minecraft:iron_ingot" to sourceKey))

        val html = drillChainFragment(testProject(), tree, emptyMap(), overrides = overrides, graph = graph, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "active-choices")
        assertContains(html, "Your choices")
        // Item name appears in row label
        assertContains(html, "Iron Ingot")
    }

    @Test
    fun `active choices panel source pin row has edit and clear controls`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()
        val sourceKey = mine.getKey()
        val overrides = PlanOverrides(sourceByItem = mapOf("minecraft:iron_ingot" to sourceKey))

        val html = drillChainFragment(testProject(worldId = 1, projectId = 2), tree, emptyMap(), overrides = overrides, graph = graph, stackSizes = StackSizes.UNKNOWN)

        // Edit control: hx-get to /sources
        assertContains(html, "/sources?node=")
        assertContains(html, "active-choice__edit")
        // Clear control: hx-delete to /override
        assertContains(html, "hx-delete")
        assertContains(html, "/override")
        assertContains(html, "active-choice__clear")
    }

    @Test
    fun `active choices panel renders a row for a tag member override`() {
        val tree = TargetTree(
            // Resolved tag: the chain now shows oak_planks, not the tag node
            item = item("oak_planks", "Oak Planks"),
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.RESOLVED,
            source = craft,
        )
        val graph = planksTagGraph()
        val overrides = PlanOverrides(tagMember = mapOf("#minecraft:planks" to "minecraft:oak_planks"))

        val html = drillChainFragment(testProject(), tree, emptyMap(), overrides = overrides, graph = graph, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "active-choices")
        // Tag name in label
        assertContains(html, "Any Planks")
        // Member name in label after arrow
        assertContains(html, "Oak Planks")
        assertFalse(html.contains("→"), "No arrow glyph in the choices label")
    }

    @Test
    fun `active choices panel tag member row has edit and clear controls`() {
        val tree = TargetTree(
            item = item("oak_planks", "Oak Planks"),
            quantityIfAlone = 320,
            craftsIfAlone = 320,
            status = PlanNodeStatus.RESOLVED,
            source = craft,
        )
        val graph = planksTagGraph()
        val overrides = PlanOverrides(tagMember = mapOf("#minecraft:planks" to "minecraft:oak_planks"))

        val html = drillChainFragment(testProject(worldId = 1, projectId = 2), tree, emptyMap(), overrides = overrides, graph = graph, stackSizes = StackSizes.UNKNOWN)

        // Edit control uses the tag id (not the member id) in the node param
        assertContains(html, "sources?node=")
        assertContains(html, "active-choice__edit")
        // Clear control
        assertContains(html, "hx-delete")
        assertContains(html, "/override")
        assertContains(html, "active-choice__clear")
    }

    @Test
    fun `active choices panel renders both source and tag member rows`() {
        val tree = TargetTree(
            item = item("iron_pickaxe", "Iron Pickaxe"),
            quantityIfAlone = 2,
            craftsIfAlone = 2,
            status = PlanNodeStatus.RESOLVED,
            source = craft,
        )
        // Build a combined graph with iron ingot AND the planks tag
        val ironIngot = item("iron_ingot", "Iron Ingot")
        val oakPlanks = Item("minecraft:oak_planks", "Oak Planks")
        val sprucePlanks = Item("minecraft:spruce_planks", "Spruce Planks")
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(oakPlanks, sprucePlanks))
        val builder = ItemSourceGraph.builder()
        builder.addItemNode(ironIngot)
        builder.addItemNode(tag)
        val graph = builder.build()

        val overrides = PlanOverrides(
            sourceByItem = mapOf("minecraft:iron_ingot" to mine.getKey()),
            tagMember = mapOf("#minecraft:planks" to "minecraft:oak_planks"),
        )

        val html = drillChainFragment(testProject(), tree, emptyMap(), overrides = overrides, graph = graph, stackSizes = StackSizes.UNKNOWN)

        assertContains(html, "active-choices")
        assertContains(html, "Iron Ingot")
        assertContains(html, "Any Planks")
    }

    @Test
    fun `active choices panel picker slot has panel-specific id to avoid collision with chain slots`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val overrides = PlanOverrides(sourceByItem = mapOf("minecraft:iron_ingot" to mine.getKey()))

        val html = drillChainFragment(testProject(), tree, emptyMap(), overrides = overrides, stackSizes = StackSizes.UNKNOWN)

        // Panel picker slot uses "panel-picker-" prefix, distinct from chain's "picker-" slots
        assertContains(html, "panel-picker-minecraft-iron-ingot")
    }

    // -------------------------------------------------------------------------
    // synthesizeTagNode — absent-tag picker path
    // -------------------------------------------------------------------------

    @Test
    fun `synthesizeTagNode returns OPEN_TAG TargetTree for a known tag id`() {
        val graph = planksTagGraph()
        val node = synthesizeTagNode("#minecraft:planks", graph)

        assertNotNull(node, "Expected a synthesized TargetTree for a known tag, got null")
        assertEquals(PlanNodeStatus.OPEN_TAG, node.status)
        // Item should be the MinecraftTag
        assertTrue(node.item is MinecraftTag, "Expected item to be MinecraftTag, got: ${node.item}")
        assertEquals("#minecraft:planks", node.item.id)
    }

    @Test
    fun `synthesizeTagNode returns null for a non-tag item id`() {
        val graph = ironGraph()
        // "minecraft:iron_ingot" does not start with "#" — not a tag
        val node = synthesizeTagNode("minecraft:iron_ingot", graph)

        assertNull(node, "Expected null for a non-tag id")
    }

    @Test
    fun `synthesizeTagNode returns null when graph is null`() {
        val node = synthesizeTagNode("#minecraft:planks", graph = null)

        assertNull(node, "Expected null when graph is null")
    }

    @Test
    fun `synthesizeTagNode returns null when tag is not in the graph`() {
        // Graph with no tags at all
        val builder = ItemSourceGraph.builder()
        builder.addItemNode(Item("minecraft:iron_ingot", "Iron Ingot"))
        val graph = builder.build()

        val node = synthesizeTagNode("#minecraft:unknown_tag", graph)

        assertNull(node, "Expected null for an unknown tag id")
    }

    // -------------------------------------------------------------------------
    // Fix 1: active choices panel present on full-page ?drill= deep-link render
    // -------------------------------------------------------------------------

    /**
     * Regression: on a hard browser reload of a `?drill=` URL, `drillChainContent` is called
     * directly in the page shell (not via the HTMX fragment path). Before the fix it was called
     * without `overrides`/`graph` so the Active choices panel was silently absent even when
     * the project had active overrides. This test verifies the panel is present when
     * `drillChainContent` receives non-empty overrides — as it now does via the fixed
     * `handleGetProject` path.
     */
    @Test
    fun `drillChainContent renders active choices panel when overrides are passed (full-page deep-link path)`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RESOLVED,
            source = mine,
        )
        val graph = ironGraph()
        val overrides = PlanOverrides(sourceByItem = mapOf("minecraft:iron_ingot" to mine.getKey()))

        // Mimics the exact call in ProjectDetailPage.kt for the ?drill= deep-link path.
        val html = createHTML().div {
            drillChainContent(
                project = testProject(worldId = 1, projectId = 2),
                target = tree,
                candidateCounts = emptyMap(),
                overrides = overrides,
                graph = graph,
            stackSizes = StackSizes.UNKNOWN,
)
        }

        // Panel must be present — this was the bug: on full-page load it was missing.
        assertTrue(html.contains("active-choices"), "Active choices panel must render on full-page ?drill= load when overrides exist")
        assertContains(html, "Your choices")
        assertContains(html, "Iron Ingot")
    }

    @Test
    fun `drillChainContent omits active choices panel when overrides are empty (full-page deep-link path)`() {
        val tree = TargetTree(
            item = item("iron_ingot", "Iron Ingot"),
            quantityIfAlone = 64,
            craftsIfAlone = 64,
            status = PlanNodeStatus.RAW_GATHER,
            source = mine,
        )

        val html = createHTML().div {
            drillChainContent(
                project = testProject(),
                target = tree,
                candidateCounts = emptyMap(),
                overrides = PlanOverrides.NONE,
                graph = null,
            stackSizes = StackSizes.UNKNOWN,
)
        }

        assertFalse(html.contains("active-choices"), "Panel must not render when overrides are empty on full-page load")
    }

    @Test
    fun `nodePickerFragment with synthesized tag node renders tag member picker`() {
        val oakPlanks = Item("minecraft:oak_planks", "Oak Planks")
        val sprucePlanks = Item("minecraft:spruce_planks", "Spruce Planks")
        val tag = MinecraftTag("#minecraft:planks", "Any Planks", listOf(oakPlanks, sprucePlanks))
        val graph = planksTagGraph()

        // Synthesize a TargetTree as the absent-node path would produce
        val synthNode = TargetTree(
            item = tag,
            quantityIfAlone = 0L,
            craftsIfAlone = 0L,
            status = PlanNodeStatus.OPEN_TAG,
            source = null,
        )

        val html = nodePickerFragment(
            worldId = 1,
            projectId = 2,
            targetItemId = "minecraft:chest",
            node = synthNode,
            graph = graph,
            activeSourceKey = null,
            activeMemberId = "minecraft:oak_planks",
        )

        // Should render the tag-member picker with both planks options
        assertContains(html, "Which should the plan use in recipes?")
        assertContains(html, "Oak Planks")
        assertContains(html, "Spruce Planks")
        // Active member is marked selected
        assertContains(html, "picker-opt--sel")
        // Clear override shown because member override is active
        assertContains(html, "Clear override")
    }
}
