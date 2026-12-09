package app.mcorg.data.minecraft.extract.loot

import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LootTableParserTest {

    private lateinit var parser: LootTableParser

    @BeforeEach
    fun setup() {
        parser = LootTableParser(
            path = Path.of("/tmp/test"),
            version = MinecraftVersion.Release(1, 21, 0)
        )
    }

    private fun parse(jsonString: String): Result<*, ResourceSource> = runBlocking {
        parser.parse(Json.parseToJsonElement(jsonString), "test.json")
    }

    @Test
    fun `parses loot table with items`() {
        val json = """
        {
            "type": "minecraft:block",
            "pools": [
                {
                    "entries": [
                        {"type": "minecraft:item", "name": "minecraft:diamond"}
                    ]
                }
            ]
        }
        """
        val source = assertResultSuccess(parse(json))
        assertEquals(ResourceSource.SourceType.LootTypes.BLOCK, source.type)
        assertEquals(1, source.producedItems.size)
        assertIs<Item>(source.producedItems[0].first)
        assertEquals("minecraft:diamond", source.producedItems[0].first.id)
        assertEquals(ResourceQuantity.ExpectedYield(1.0), source.producedItems[0].second)
    }

    @Test
    fun `handles no-pools loot table`() {
        val json = """
        {
            "type": "minecraft:block"
        }
        """
        val source = assertResultSuccess(parse(json))
        assertTrue(source.producedItems.isEmpty())
    }

    @Test
    fun `a table missing both type and pools fails instead of throwing`() {
        assertResultFailure(parse("""{}"""))
    }

    @Test
    fun `parses tag entries as MinecraftTag`() {
        val json = """
        {
            "type": "minecraft:chest",
            "pools": [
                {
                    "entries": [
                        {"type": "minecraft:tag", "tag": "minecraft:logs"}
                    ]
                }
            ]
        }
        """
        val source = assertResultSuccess(parse(json))
        assertIs<MinecraftTag>(source.producedItems[0].first)
        assertEquals("#minecraft:logs", source.producedItems[0].first.id)
    }

    @Test
    fun `entries sharing a pool split the expected yield`() {
        val json = """
        {
            "type": "minecraft:entity",
            "pools": [
                {
                    "entries": [
                        {"type": "minecraft:item", "name": "minecraft:bone"},
                        {"type": "minecraft:item", "name": "minecraft:arrow"}
                    ]
                }
            ]
        }
        """
        val source = assertResultSuccess(parse(json))
        source.producedItems.forEach { (_, quantity) ->
            assertEquals(ResourceQuantity.ExpectedYield(0.5), quantity)
        }
    }

    @Test
    fun `routes different loot table types correctly`() {
        val types = listOf(
            "minecraft:block" to ResourceSource.SourceType.LootTypes.BLOCK,
            "minecraft:entity" to ResourceSource.SourceType.LootTypes.ENTITY,
            "minecraft:chest" to ResourceSource.SourceType.LootTypes.CHEST,
            "minecraft:fishing" to ResourceSource.SourceType.LootTypes.FISHING,
        )

        for ((typeString, expectedType) in types) {
            val json = """{"type": "$typeString", "pools": [{"entries": [{"type": "minecraft:item", "name": "minecraft:stone"}]}]}"""
            val source = assertResultSuccess(parse(json))
            assertEquals(expectedType, source.type, "Type mismatch for $typeString")
        }
    }

    @Test
    fun `unknown loot table type maps to UNKNOWN`() {
        // SourceType.of returns UNKNOWN for unrecognized types rather than null
        val json = """
        {
            "type": "minecraft:completely_unknown",
            "pools": [
                {"entries": [{"type": "minecraft:item", "name": "minecraft:stone"}]}
            ]
        }
        """
        val source = assertResultSuccess(parse(json))
        assertEquals(ResourceSource.SourceType.UNKNOWN, source.type)
    }

    @Test
    fun `each kind of mob in an alternatives list is its own source, not a fallback for the one before`() {
        val json = """
        {
            "type": "minecraft:gift",
            "pools": [{"rolls": 1, "entries": [{"type": "minecraft:alternatives", "children": [
                {"type": "minecraft:item", "name": "minecraft:egg",
                 "condition": {"type": "minecraft:entity_properties", "entity": "this", "predicate": {"minecraft:components": {"minecraft:chicken/variant": "minecraft:temperate"}}}},
                {"type": "minecraft:item", "name": "minecraft:blue_egg",
                 "condition": {"type": "minecraft:entity_properties", "entity": "this", "predicate": {"minecraft:components": {"minecraft:chicken/variant": "minecraft:cold"}}}}
            ]}]}]
        }
        """
        val source = assertResultSuccess(parse(json))
        assertEquals(
            mapOf("minecraft:egg" to ResourceQuantity.ExpectedYield(1.0), "minecraft:blue_egg" to ResourceQuantity.ExpectedYield(1.0)),
            source.producedItems.associate { it.first.id to it.second },
        )
    }
}
