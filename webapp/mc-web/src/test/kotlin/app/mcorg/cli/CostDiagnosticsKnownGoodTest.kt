package app.mcorg.cli

import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.engine.model.SourceNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sweep's "broken" column compares source types, not labels (MCO-716): no wording on a
 * page can make a correct pick read as broken.
 */
class CostDiagnosticsKnownGoodTest {

    private val nuggetByCrafting = SourceNode(SourceType.RecipeTypes.CRAFTING_SHAPELESS, "iron_nugget.json")
    private val copperByBlasting = SourceNode(SourceType.RecipeTypes.BLASTING, "copper_ingot_from_blasting_raw_copper.json")

    @Test
    fun `a pick of any crafting type is not broken`() {
        val picks = mapOf(
            "minecraft:iron_nugget" to nuggetByCrafting,
            "minecraft:bowl" to SourceNode(SourceType.RecipeTypes.CRAFTING_SHAPED, "bowl.json"),
            "minecraft:copper_ingot" to copperByBlasting,
        )
        assertTrue(brokenKnownGood(picks).isEmpty())
    }

    @Test
    fun `a pick of another type is broken`() {
        val picks = mapOf(
            "minecraft:iron_nugget" to SourceNode(SourceType.LootTypes.CHEST, "chests/simple_dungeon.json"),
            "minecraft:copper_ingot" to SourceNode(SourceType.RecipeTypes.SMELTING, "copper_ingot.json"),
        )
        assertEquals(listOf("iron_nugget", "copper_ingot"), brokenKnownGood(picks).map { it.name })
    }

    @Test
    fun `an item with no pick is not broken`() {
        assertTrue(brokenKnownGood(emptyMap()).isEmpty())
    }
}
