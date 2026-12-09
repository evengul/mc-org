package app.mcorg.engine.plan

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftId
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.domain.services.ItemSourceGraphBuilder
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MCO-651: a drop whose rate the data does not give is read as one per attempt, so it is used only
 * when nothing with a known yield can make the item. The fixtures are the cases real data produced
 * once loot conditions were read (MCO-647).
 */
class UnknownYieldTest {

    private fun item(id: String): Item = Item(id, id.substringAfterLast(':'))

    private fun drop(type: SourceType, filename: String, output: String, quantity: ResourceQuantity) =
        ResourceSource(type = type, filename = filename, producedItems = listOf(item(output) as MinecraftId to quantity))

    private fun recipe(filename: String, inputs: List<String>, output: String) = ResourceSource(
        type = SourceType.RecipeTypes.CRAFTING_SHAPELESS,
        filename = filename,
        requiredItems = inputs.map { item(it) as MinecraftId to ResourceQuantity.ItemQuantity(1) },
        producedItems = listOf(item(output) as MinecraftId to ResourceQuantity.ItemQuantity(1)),
    )

    private fun model(sources: List<ResourceSource>) =
        UnitCostModel(ItemSourceGraphBuilder.buildFromResourceSources(sources), effort = EffortTable.DEFAULT)

    private val rabbit = drop(SourceType.LootTypes.ENTITY, "entities/rabbit.json", "minecraft:rabbit_foot", ResourceQuantity.ExpectedYield(0.1))
    private val husk = drop(SourceType.LootTypes.ENTITY, "entities/husk.json", "minecraft:rabbit_foot", ResourceQuantity.Unknown)

    @Test
    fun `a known rate beats a drop whose rate is unknown, however small the known one is`() {
        val model = model(listOf(rabbit, husk))
        assertEquals("minecraft:entity:entities/rabbit.json", model.best(item("minecraft:rabbit_foot"))?.getKey())
    }

    @Test
    fun `the outranked drop is still listed, priced, after the known one`() {
        val ranked = model(listOf(husk, rabbit)).ranked(item("minecraft:rabbit_foot"))
        assertEquals(
            listOf("minecraft:entity:entities/rabbit.json", "minecraft:entity:entities/husk.json"),
            ranked.map { it.first.getKey() },
        )
        assertTrue(ranked.all { it.second < UnitCostModel.UNREACHABLE }, "the husk has a price, only not a rate: $ranked")
    }

    @Test
    fun `a drop whose rate is unknown is still a way to get an item that has no other`() {
        val egg = drop(SourceType.LootTypes.GIFT, "gameplay/chicken_lay.json", "minecraft:blue_egg", ResourceQuantity.Unknown)
        val model = model(listOf(egg))
        assertEquals("minecraft:gift:gameplay/chicken_lay.json", model.best(item("minecraft:blue_egg"))?.getKey())
        assertTrue(model.cost.getValue("minecraft:blue_egg") < UnitCostModel.UNREACHABLE)
    }

    @Test
    fun `a recipe counts as known, so it beats a drop of unknown rate even when it costs more`() {
        val sources = listOf(
            drop(SourceType.LootTypes.ENTITY, "entities/magma_cube.json", "minecraft:magma_cream", ResourceQuantity.Unknown),
            drop(SourceType.LootTypes.ENTITY, "entities/blaze.json", "minecraft:blaze_powder", ResourceQuantity.ExpectedYield(0.5)),
            drop(SourceType.LootTypes.ENTITY, "entities/slime.json", "minecraft:slime_ball", ResourceQuantity.ExpectedYield(1.0)),
            recipe("magma_cream.json", listOf("minecraft:blaze_powder", "minecraft:slime_ball"), "minecraft:magma_cream"),
        )
        assertEquals("minecraft:crafting_shapeless:magma_cream.json", model(sources).best(item("minecraft:magma_cream"))?.getKey())
    }

    @Test
    fun `a source that simply makes one, like milking a cow, is not a rate the data lacks`() {
        val milk = drop(SourceType.LootTypes.ENTITY_INTERACT, "milk_bucket", "minecraft:milk_bucket", ResourceQuantity.ItemQuantity(1))
        val chest = drop(SourceType.LootTypes.CHEST, "chests/village.json", "minecraft:milk_bucket", ResourceQuantity.ExpectedYield(0.01))
        val ranked = model(listOf(milk, chest)).ranked(item("minecraft:milk_bucket"))
        assertEquals("minecraft:entity_interact:milk_bucket", ranked.first().first.getKey())
    }

    @Test
    fun `a known route that never prices does not hide the drop that does`() {
        // A recipe looks feasible because a tag always does, but no member of the tag has a source.
        val tagged = ResourceSource(
            type = SourceType.RecipeTypes.CRAFTING_SHAPELESS,
            filename = "froglight.json",
            requiredItems = listOf(
                app.mcorg.domain.model.minecraft.MinecraftTag("#minecraft:nothing", "Nothing", listOf(item("minecraft:unobtainium")))
                    as MinecraftId to ResourceQuantity.ItemQuantity(1)
            ),
            producedItems = listOf(item("minecraft:ochre_froglight") as MinecraftId to ResourceQuantity.ItemQuantity(1)),
        )
        val frog = drop(SourceType.LootTypes.ENTITY, "entities/magma_cube.json", "minecraft:ochre_froglight", ResourceQuantity.Unknown)
        val model = model(listOf(tagged, frog))
        assertEquals("minecraft:entity:entities/magma_cube.json", model.best(item("minecraft:ochre_froglight"))?.getKey())
        assertTrue(model.cost.getValue("minecraft:ochre_froglight") < UnitCostModel.UNREACHABLE)
    }
}
