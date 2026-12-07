package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.pipeline.idea.commonsteps.ItemFacts
import app.mcorg.pipeline.idea.single.IdeaMaterial
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-644 — Makes and Materials on a design's page. Carries over what the old Produces and
 * Materials tests pinned (MCO-412, MCO-463) that still holds in the new shape.
 */
class DesignPageTablesTest {

    private fun makes(modes: List<IdeaProductionMode>, items: Map<String, ItemFacts> = emptyMap()) =
        createHTML().div { designMakes(modes, items) }

    private fun materials(
        materials: List<IdeaMaterial>,
        modes: List<IdeaProductionMode> = emptyList(),
        items: Map<String, ItemFacts> = emptyMap(),
    ) = createHTML().div { designMaterials(materials, modes, items) }

    private fun mode(name: String, position: Int, vararg rates: Pair<String, Int?>) =
        IdeaProductionMode(id = position + 1, name = name, position = position, rates = rates.toMap())

    private fun variant(name: String, position: Int, requirements: Map<String, Int>) = IdeaProductionMode(
        id = position + 1, name = name, position = position, rates = emptyMap(),
        kind = IdeaModeKind.BUILD_TIME, requirements = requirements,
    )

    // --- Makes ------------------------------------------------------------------------------------

    @Test
    fun `a design that makes nothing renders no section at all`() {
        assertFalse(makes(emptyList()).contains("design-makes"))
        assertFalse(makes(listOf(mode("Default", 0))).contains("design-makes"))
    }

    @Test
    fun `one mode shows item and rate per hour, without a Mode column`() {
        val html = makes(listOf(mode("Default", 0, "minecraft:gravel" to 82_901)))

        assertContains(html, "82,901 / hour")
        assertFalse(html.contains(">Mode<"))
        assertFalse(html.contains("Default"), "the implicit mode's name is not the author's choice")
    }

    @Test
    fun `several modes get a Mode column and a count of modes`() {
        val html = makes(listOf(mode("Cherry", 0, "minecraft:cherry_log" to 71_700), mode("Birch", 1, "minecraft:birch_log" to 57_700)))

        assertContains(html, ">Mode<")
        assertContains(html, ">Cherry<")
        assertContains(html, "2 modes")
    }

    @Test
    fun `rows read largest first, and an unmeasured item keeps its row`() {
        val html = makes(listOf(mode("Default", 0, "minecraft:string" to 10, "minecraft:gravel" to 900, "minecraft:flint" to null)))

        assertTrue(html.indexOf("Gravel") < html.indexOf("String"))
        assertContains(html, "rate unknown")
    }

    @Test
    fun `the catalog's name and kind are used when there is one`() {
        val html = makes(
            listOf(mode("Default", 0, "minecraft:gravel" to 1)),
            mapOf("minecraft:gravel" to ItemFacts("Gravel (Block)", 64)),
        )

        assertContains(html, "<span class=\"item-name__kind\">block</span>")
    }

    @Test
    fun `beyond five rows the rest fold behind Show all`() {
        val rates = (1..13).map { "minecraft:item_$it" to it * 100 }.toTypedArray()
        val html = makes(listOf(mode("Default", 0, *rates)))

        assertEquals(8, Regex("class=\"design-fold__more\"").findAll(html).count())
        assertContains(html, "Show all 13")
        assertContains(html, "design-fold design-fold--split")
    }

    @Test
    fun `with a Mode column the rows stay in one table, too narrow to split`() {
        val modes = (1..7).map { mode("Mode $it", it, "minecraft:log_$it" to it * 100) }
        val html = makes(modes)

        assertEquals(1, Regex("<table").findAll(html).count())
        assertFalse(html.contains("design-fold--split"))
    }

    @Test
    fun `five or fewer rows have no toggle`() {
        val html = makes(listOf(mode("Default", 0, "minecraft:a" to 1, "minecraft:b" to 2)))

        assertFalse(html.contains("design-fold__toggle"))
        assertFalse(html.contains("Show all"))
    }

    // --- Materials --------------------------------------------------------------------------------

    @Test
    fun `no materials renders nothing`() {
        assertFalse(materials(emptyList()).contains("design-materials"))
    }

    @Test
    fun `materials are a closed disclosure with the count, the sum and the most`() {
        val html = materials(
            listOf(
                IdeaMaterial("minecraft:white_concrete", "White Concrete (Block)", 512),
                IdeaMaterial("minecraft:hopper", "Hopper (Block)", 448),
                IdeaMaterial("minecraft:redstone_wire", null, 213),
            ),
            items = mapOf("minecraft:white_concrete" to ItemFacts(null, 64), "minecraft:hopper" to ItemFacts(null, 64)),
        )

        assertContains(html, "<details class=\"design-page__block design-page__block--materials design-disclosure\" id=\"design-materials\">")
        assertContains(html, "3 materials · 1,173 items")
        // Rows round up to stacks; an item with no known stack size stays a plain count (MCO-707).
        assertContains(html, "Most: White Concrete 8 st, Hopper 7 st, Redstone Wire 213")
    }

    @Test
    fun `a design whose materials live on its variants shows each variant's list`() {
        val html = materials(
            emptyList(),
            listOf(
                variant("1 module", 0, mapOf("minecraft:cobblestone" to 400)),
                variant("4 modules", 1, mapOf("minecraft:cobblestone" to 1_600, "minecraft:hopper" to 256)),
            ),
        )

        assertContains(html, "Built 2 ways, each with its own list")
        assertContains(html, "1 module")
        assertContains(html, "2 materials · 1,856 items")
    }

    @Test
    fun `the base list wins when both exist`() {
        val html = materials(
            listOf(IdeaMaterial("minecraft:stone", "Stone", 12)),
            listOf(variant("1 module", 0, mapOf("minecraft:cobblestone" to 400))),
        )

        assertFalse(html.contains("1 module"))
        assertContains(html, "1 material · 12 items")
    }

    @Test
    fun `item names fall back to a tidied id`() {
        assertEquals("Iron Ingot", itemDisplayName("minecraft:iron_ingot", null))
        assertEquals("TNT", itemDisplayName("minecraft:tnt", "TNT (Block)"))
    }
}
