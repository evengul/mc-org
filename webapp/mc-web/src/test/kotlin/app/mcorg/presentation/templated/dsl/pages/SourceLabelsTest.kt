package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.engine.model.SourceNode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceLabelsTest {

    private val everyType = SourceType.all() + SourceType.UNKNOWN + SourceType.RecipeTypes.IGNORED

    @Test
    fun `every source type has a sentence-case label`() {
        for (type in everyType) {
            val label = sourceMethodLabel(type)
            assertTrue(label.first().isUpperCase(), "$type → \"$label\" starts lower case")
            // Sentence case: only the first word is capitalised.
            val laterWords = label.split(' ', '-').drop(1)
            assertTrue(laterWords.none { it.first().isUpperCase() }, "$type → \"$label\" is not sentence case")
        }
    }

    @Test
    fun `only the unknown type falls back to Unknown`() {
        val unknown = everyType.filter { sourceMethodLabel(it) == "Unknown" }
        assertEquals(listOf(SourceType.UNKNOWN), unknown)
    }

    @Test
    fun `labels the methods the plan shows`() {
        assertEquals("Break block", sourceMethodLabel(SourceType.LootTypes.BLOCK))
        assertEquals("Entity drop", sourceMethodLabel(SourceType.LootTypes.ENTITY))
        assertEquals("Chest loot", sourceMethodLabel(SourceType.LootTypes.CHEST))
        assertEquals("Gift drop", sourceMethodLabel(SourceType.LootTypes.GIFT))
        assertEquals("Crafting", sourceMethodLabel(SourceType.RecipeTypes.CRAFTING_TRANSMUTE))
        assertEquals("Campfire cooking", sourceMethodLabel(SourceType.RecipeTypes.CAMPFIRE_COOKING))
        assertEquals("Librarian trade", sourceMethodLabel(SourceType.TradeTypes.LIBRARIAN))
    }

    @Test
    fun `block and entity sources are named by what is broken or killed`() {
        assertEquals("Break block · Iron ore", sourceName(SourceNode(SourceType.LootTypes.BLOCK, "blocks/iron_ore.json")))
        assertEquals("Entity drop · Zombie", sourceName(SourceNode(SourceType.LootTypes.ENTITY, "entities/zombie.json")))
        assertEquals("Interact · Sheep", sourceName(SourceNode(SourceType.LootTypes.ENTITY_INTERACT, "entities/sheep.json")))
        assertEquals("Crafting", sourceName(SourceNode(SourceType.RecipeTypes.CRAFTING_SHAPED, "iron_pickaxe.json")))
        assertEquals("Chest loot", sourceName(SourceNode(SourceType.LootTypes.CHEST, "chests/desert_pyramid.json")))
    }

    @Test
    fun `loot tables named by their file are only the bare-typed ones`() {
        assertEquals("Desert pyramid", lootTableName(SourceNode(SourceType.LootTypes.CHEST, "chests/desert_pyramid.json")))
        assertNull(lootTableName(SourceNode(SourceType.LootTypes.BLOCK_INTERACT, "blocks/sweet_berry_bush.json")))
        assertNull(lootTableName(SourceNode(SourceType.LootTypes.ENTITY, "entities/zombie.json")))
    }

    @Test
    fun `a source key is labelled by its method, and a bad key is prettified`() {
        assertEquals("Break block", trySourceMethodLabel("minecraft:block:blocks/iron_ore.json"))
        assertEquals("Garbage", trySourceMethodLabel("garbage"))
    }
}
