package app.mcorg.data.minecraft.extract.loot

import kotlin.test.assertIs
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntryParserTest {

    private lateinit var entryParser: LootTableParser

    @BeforeEach
    fun setup() {
        entryParser = LootTableParser(
            path = Path.of("/tmp/test"),
            version = MinecraftVersion.Release(1, 21, 0)
        )
    }

    private fun parseEntry(jsonString: String): Result<*, LootEntry> = runBlocking {
        entryParser.parseEntry(Json.parseToJsonElement(jsonString), "test.json")
    }

    private fun LootEntry.itemIds(): Set<String> = drops.map { it.itemId }.toSet()

    @Test
    fun `parses empty entry type`() {
        val entry = assertResultSuccess(parseEntry("""{"type": "minecraft:empty"}"""))
        assertTrue(entry.drops.isEmpty())
        assertEquals(1.0, entry.weight)
    }

    @Test
    fun `parses item entry type`() {
        val entry = assertResultSuccess(parseEntry("""{"type": "minecraft:item", "name": "minecraft:diamond"}"""))
        assertEquals(setOf("minecraft:diamond"), entry.itemIds())
        assertEquals(1.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `reads entry weight`() {
        val entry = assertResultSuccess(
            parseEntry("""{"type": "minecraft:item", "name": "minecraft:diamond", "weight": 5}""")
        )
        assertEquals(5.0, entry.weight)
    }

    @Test
    fun `set_count with a constant becomes the drop count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:stick",
            "functions": [{"function": "minecraft:set_count", "count": 3}]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(3.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `set_count with a uniform range averages it`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:redstone",
            "functions": [{"function": "minecraft:set_count", "count": {"type": "minecraft:uniform", "min": 1, "max": 3}}]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(2.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `set_count with add accumulates on the running count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:bone",
            "functions": [
                {"function": "minecraft:set_count", "count": 2},
                {"function": "minecraft:set_count", "count": 1, "add": true}
            ]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(3.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `an unrecognized count provider yields an unknown count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "functions": [{"function": "minecraft:set_count", "count": {"type": "minecraft:score", "target": "this", "score": "x"}}]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertNull(entry.drops.single().countPerSelection)
    }

    @Test
    fun `an added draw below zero takes items away, it is not clamped like a count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:stick",
            "functions": [
                {"function": "minecraft:set_count", "count": 2},
                {"function": "minecraft:set_count", "add": true, "count": {"type": "minecraft:uniform", "min": -1, "max": 1}}
            ]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(2.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `a binomial count averages n times p`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:melon_seeds",
            "functions": [{"function": "minecraft:set_count", "count": {"type": "minecraft:binomial", "n": 3, "p": 0.5}}]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(1.5, entry.drops.single().countPerSelection)
    }

    @Test
    fun `parses tag entry with tag field`() {
        val entry = assertResultSuccess(parseEntry("""{"type": "minecraft:tag", "tag": "minecraft:logs"}"""))
        assertEquals(setOf("#minecraft:logs"), entry.itemIds())
    }

    @Test
    fun `parses tag entry with name fallback`() {
        val entry = assertResultSuccess(parseEntry("""{"type": "minecraft:tag", "name": "minecraft:planks"}"""))
        assertEquals(setOf("#minecraft:planks"), entry.itemIds())
    }

    // --- 26.3 format (MCO-567) ---------------------------------------------------------
    // The holder `functions` became `modifier`, its discriminator `function` became `type`,
    // a lone modifier may be written inline as an object, and a tag entry names its tag
    // under `items` with the `#` already in the value.

    @Test
    fun `parses tag entry with items field, whose value already carries the hash`() {
        val entry = assertResultSuccess(
            parseEntry("""{"type": "minecraft:tag", "expand": true, "items": "#minecraft:creeper_drop_music_discs"}""")
        )
        assertEquals(setOf("#minecraft:creeper_drop_music_discs"), entry.itemIds())
    }

    @Test
    fun `set_count under a modifier list becomes the drop count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:stick",
            "modifier": [{"type": "minecraft:set_count", "count": 3}]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(3.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `set_count written inline as a single modifier object becomes the drop count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:gunpowder",
            "modifier": {"type": "minecraft:set_count", "count": {"type": "minecraft:uniform", "min": 0, "max": 2}}
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(1.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `set_count with add accumulates under a modifier holder too`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:bone",
            "modifier": [
                {"type": "minecraft:set_count", "count": 2},
                {"type": "minecraft:set_count", "count": 1, "add": true}
            ]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(3.0, entry.drops.single().countPerSelection)
    }

    @Test
    fun `a modifier that is not set_count leaves the count at one`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:diamond",
            "modifier": {"type": "minecraft:explosion_decay"}
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(1.0, entry.drops.single().countPerSelection)
    }

    /**
     * The pre-26.3 spelling of the discriminator must not be read out of a `modifier` holder,
     * nor the 26.3 one out of a `functions` holder. Trying both interchangeably would make a
     * half-migrated entry parse as though it were whole.
     *
     * Until MCO-648 such an entry parsed with the count left at 1.0, which is the silent
     * failure MCO-567 nearly shipped. A modifier whose discriminator is not where its holder
     * says it is now fails the file.
     */
    @Test
    fun `a modifier holder does not read the old function discriminator`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "modifier": [{"function": "minecraft:set_count", "count": 9}]
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `a functions holder does not read the new type discriminator`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "functions": [{"type": "minecraft:set_count", "count": 9}]
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `fails when a modifier in the list is not an object`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "functions": ["minecraft:set_count"]
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `fails when the modifier holder is neither a list nor an object`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "modifier": "minecraft:set_count"
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `fails when a modifier's discriminator is not a string`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "modifier": {"type": {"id": "minecraft:set_count"}, "count": 9}
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `a modifier on a tag entry fails the same way`() {
        val json = """
        {
            "type": "minecraft:tag",
            "name": "minecraft:creeper_drop_music_discs",
            "functions": [{"type": "minecraft:set_count", "count": 2}]
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `parses dynamic entry with contents`() {
        val entry = assertResultSuccess(parseEntry("""{"type": "minecraft:dynamic", "name": "minecraft:contents"}"""))
        assertTrue(entry.drops.isEmpty())
    }

    @Test
    fun `parses dynamic entry with sherds`() {
        val entry = assertResultSuccess(parseEntry("""{"type": "minecraft:dynamic", "name": "minecraft:sherds"}"""))
        assertEquals(setOf("#minecraft:decorated_pot_sherds"), entry.itemIds())
        assertNull(entry.drops.single().countPerSelection)
    }

    @Test
    fun `fails on unknown dynamic entry name`() {
        assertResultFailure(parseEntry("""{"type": "minecraft:dynamic", "name": "minecraft:unknown_type"}"""))
    }

    @Test
    fun `alternatives keep a Silk Touch child's item, without a yield, and the next child carries it`() {
        val json = """
        {
            "type": "minecraft:alternatives",
            "children": [
                {
                    "type": "minecraft:item",
                    "name": "minecraft:diamond_ore",
                    "conditions": [{"condition": "minecraft:match_tool", "predicate": {"predicates": {"minecraft:enchantments": [{"enchantments": "minecraft:silk_touch", "levels": {"min": 1}}]}}}]
                },
                {"type": "minecraft:item", "name": "minecraft:diamond"}
            ]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(setOf("minecraft:diamond_ore", "minecraft:diamond"), entry.itemIds())
        assertNull(entry.drops.first { it.itemId == "minecraft:diamond_ore" }.countPerSelection)
        assertEquals(1.0, entry.drops.first { it.itemId == "minecraft:diamond" }.countPerSelection)
    }

    @Test
    fun `an unconditional child shadows the children after it`() {
        val json = """
        {
            "type": "minecraft:alternatives",
            "children": [
                {"type": "minecraft:item", "name": "minecraft:cobblestone"},
                {"type": "minecraft:item", "name": "minecraft:stone"}
            ]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(1.0, entry.drops.first { it.itemId == "minecraft:cobblestone" }.countPerSelection)
        assertNull(entry.drops.first { it.itemId == "minecraft:stone" }.countPerSelection)
    }

    @Test
    fun `parses nested alternatives`() {
        val json = """
        {
            "type": "minecraft:alternatives",
            "children": [
                {
                    "type": "minecraft:alternatives",
                    "children": [
                        {"type": "minecraft:item", "name": "minecraft:diamond"}
                    ]
                },
                {"type": "minecraft:empty"}
            ]
        }
        """
        val entry = assertResultSuccess(parseEntry(json))
        assertEquals(setOf("minecraft:diamond"), entry.itemIds())
    }

    @Test
    fun `fails on unknown entry type`() {
        assertResultFailure(parseEntry("""{"type": "minecraft:unknown_type"}"""))
    }

    @Test
    fun `fails when type field is missing`() {
        assertResultFailure(parseEntry("""{"name": "minecraft:diamond"}"""))
    }

    @Test
    fun `parses multiple entries`() {
        val entries = Json.parseToJsonElement("""
            [
                {"type": "minecraft:item", "name": "minecraft:diamond"},
                {"type": "minecraft:item", "name": "minecraft:gold_ingot"},
                {"type": "minecraft:empty"}
            ]
        """)
        val result = runBlocking {
            entryParser.parseEntries(
                entries as kotlinx.serialization.json.JsonArray,
                "test.json"
            )
        }
        val parsed = assertResultSuccess(result)
        assertEquals(3, parsed.size)
        assertEquals(
            setOf("minecraft:diamond", "minecraft:gold_ingot"),
            parsed.flatMap { it.drops }.map { it.itemId }.toSet()
        )
    }

    // MCO-648, from review.

    @Test
    fun `fails when a set_count modifier has no count`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "functions": [{"function": "minecraft:set_count"}]
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `an unknown count provider does not stop later modifiers being checked`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "functions": [
                {"function": "minecraft:set_count", "count": {"type": "minecraft:enchantment_level"}},
                42
            ]
        }
        """
        assertResultFailure(parseEntry(json))
    }

    @Test
    fun `a discriminator that is present but not a string is reported as an unknown value, not a missing key`() {
        val json = """
        {
            "type": "minecraft:item",
            "name": "minecraft:emerald",
            "modifier": {"type": 3, "count": 2}
        }
        """
        assertIs<ExtractionFailure.JsonFailure.UnknownValue>(assertResultFailure(parseEntry(json)))
    }
}
