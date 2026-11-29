package app.mcorg.pipeline.items

import app.mcorg.domain.model.minecraft.Item
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MCO-451: `/items/search` filtered by substring and then took the first twenty of a catalog
 * sorted Z→A, so "Blackstone" put "Blackstone (Block)" last and a broad query could drop the
 * wanted item altogether. The catalogs below are listed in that old descending order on purpose.
 */
class ItemSearchRankingTest {

    private fun item(name: String) = Item("minecraft:" + name.lowercase().replace(Regex("[^a-z0-9]+"), "_"), name)

    private val blackstone = listOf(
        item("Polished Blackstone Bricks (Block)"),
        item("Polished Blackstone (Block)"),
        item("Gilded Blackstone (Block)"),
        item("Cracked Polished Blackstone Bricks (Block)"),
        item("Chiseled Polished Blackstone (Block)"),
        item("Blackstone Wall (Block)"),
        item("Blackstone Stairs (Block)"),
        item("Blackstone Slab (Block)"),
        item("Blackstone (Block)"),
    )

    private fun names(items: List<Item>) = items.map { it.name }

    @Test
    fun `an exact name match ranks first, ignoring the kind suffix`() {
        val result = rankItemSearch(blackstone, "Blackstone")

        assertEquals("Blackstone (Block)", result.first().name)
    }

    @Test
    fun `exact, then prefix, then word boundary, then substring - shortest first within a tier`() {
        val catalog = blackstone + item("Unblackstoned Thing (Item)")

        val result = rankItemSearch(catalog, "blackstone")

        assertEquals(
            listOf(
                "Blackstone (Block)",
                // prefix, shortest first
                "Blackstone Slab (Block)",
                "Blackstone Wall (Block)",
                "Blackstone Stairs (Block)",
                // a word starts with the query
                "Gilded Blackstone (Block)",
                "Polished Blackstone (Block)",
                "Polished Blackstone Bricks (Block)",
                "Chiseled Polished Blackstone (Block)",
                "Cracked Polished Blackstone Bricks (Block)",
                // substring inside a word
                "Unblackstoned Thing (Item)",
            ),
            names(result),
        )
    }

    @Test
    fun `equal length within a tier breaks ascending alphabetically`() {
        val catalog = listOf(item("Zeta Rock (Block)"), item("Beta Rock (Block)"), item("Alfa Rock (Block)"))

        assertEquals(
            listOf("Alfa Rock (Block)", "Beta Rock (Block)", "Zeta Rock (Block)"),
            names(rankItemSearch(catalog, "rock")),
        )
    }

    @Test
    fun `the limit is applied after ranking, so the best match survives a broad query`() {
        // Thirty variants that all sort above the plain ingot in the old Z→A catalog order.
        val variants = (1..30).map { item("Waxed Weathered Cut Copper Variant $it (Block)") }
        val catalog = variants + item("Copper Ingot (Item)")

        val result = rankItemSearch(catalog, "copper")

        assertEquals(ITEM_SEARCH_LIMIT, result.size)
        assertEquals("Copper Ingot (Item)", result.first().name)
    }

    @Test
    fun `the kind suffix is not searchable text`() {
        val catalog = listOf(item("Stone (Block)"), item("Snow Block (Block)"), item("Stick (Item)"))

        assertEquals(listOf("Snow Block (Block)"), names(rankItemSearch(catalog, "block")))
        assertTrue(rankItemSearch(catalog, "item").isEmpty())
    }

    @Test
    fun `the same name as a block and as an item both appear, block first`() {
        val catalog = listOf(item("Redstone (Item)"), item("Redstone (Block)"))

        assertEquals(listOf("Redstone (Block)", "Redstone (Item)"), names(rankItemSearch(catalog, "redstone")))
    }

    @Test
    fun `a chosen option's full name, written back into the input, still finds that item`() {
        val catalog = listOf(item("Oak Log (Block)"), item("Stripped Oak Log (Block)"))

        assertEquals("Oak Log (Block)", rankItemSearch(catalog, "Oak Log (Block)").first().name)
    }

    @Test
    fun `re-searching a picked item puts it ahead of its block twin`() {
        val catalog = listOf(item("Redstone (Item)"), item("Redstone (Block)"))

        assertEquals(listOf("Redstone (Item)", "Redstone (Block)"), names(rankItemSearch(catalog, "Redstone (Item)")))
    }

    @Test
    fun `query case and surrounding whitespace do not matter`() {
        assertEquals("Blackstone (Block)", rankItemSearch(blackstone, "  BLACKSTONE ").first().name)
    }
}
