package app.mcorg.data.minecraft.extract.loot

import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals

class LootConditionsTest {

    private fun chance(holder: String, table: String = holder) = LootConditions.of(Json.parseToJsonElement(table))
        .chance(Json.parseToJsonElement(holder), "test.json")

    @Test
    fun `a holder without conditions always passes`() {
        assertEquals(1.0, assertResultSuccess(chance("""{"rolls": 1}""")))
    }

    @Test
    fun `the old list spelling multiplies its conditions`() {
        val holder = """{"conditions": [
            {"condition": "minecraft:killed_by_player"},
            {"condition": "minecraft:random_chance_with_enchanted_bonus", "unenchanted_chance": 0.025, "enchanted_chance": 0.035},
            {"condition": "minecraft:table_bonus", "chances": [0.5, 0.9]}
        ]}"""
        assertEquals(0.0125, assertResultSuccess(chance(holder))!!, 1e-9)
    }

    @Test
    fun `the 26_3 single spelling reads type as the discriminator`() {
        val holder = """{"condition": {"type": "minecraft:all_of", "terms": [
            {"type": "minecraft:survives_explosion"},
            {"type": "minecraft:random_chance", "chance": 0.2}
        ]}}"""
        assertEquals(0.2, assertResultSuccess(chance(holder))!!, 1e-9)
    }

    @Test
    fun `a pre-1_20 random_chance_with_looting reads its chance`() {
        assertEquals(0.3, assertResultSuccess(chance("""{"conditions": [{"condition": "minecraft:random_chance_with_looting", "chance": 0.3, "looting_multiplier": 0.1}]}""")))
    }

    @Test
    fun `any_of passes when any term does, and alternative is its old name`() {
        val anyOf = """{"conditions": [{"condition": "minecraft:any_of", "terms": [
            {"condition": "minecraft:random_chance", "chance": 0.5},
            {"condition": "minecraft:random_chance", "chance": 0.5}
        ]}]}"""
        assertEquals(0.75, assertResultSuccess(chance(anyOf)))
        assertEquals(0.75, assertResultSuccess(chance(anyOf.replace("any_of", "alternative"))))
    }

    @Test
    fun `the baseline player holds no shears and no Silk Touch, so an inverted tool check passes`() {
        assertEquals(0.0, assertResultSuccess(chance("""{"condition": "minecraft:tool/can_silk_touch"}""")))
        assertEquals(1.0, assertResultSuccess(chance("""{"condition": {"type": "minecraft:inverted", "term": "minecraft:tool/can_shear"}}""")))
        assertEquals(0.0, assertResultSuccess(chance("""{"conditions": [{"condition": "minecraft:match_tool", "predicate": {"items": ["minecraft:shears"]}}]}""")))
    }

    @Test
    fun `a pickaxe on an amethyst cluster is the right tool`() {
        assertEquals(1.0, assertResultSuccess(chance("""{"conditions": [{"condition": "minecraft:match_tool", "predicate": {"items": "#minecraft:cluster_max_harvestables"}}]}""")))
    }

    @Test
    fun `age passes only at the highest age the table checks`() {
        val table = """{"pools": [
            {"condition": {"type": "minecraft:match_block", "state": {"age": "3"}}},
            {"condition": {"type": "minecraft:match_block", "state": {"age": "2"}}}
        ]}"""
        assertEquals(1.0, assertResultSuccess(chance("""{"condition": {"type": "minecraft:match_block", "state": {"age": "3"}}}""", table)))
        assertEquals(0.0, assertResultSuccess(chance("""{"condition": {"type": "minecraft:match_block", "state": {"age": "2"}}}""", table)))
    }

    @Test
    fun `fishing in open water is the baseline, killing by a skeleton is not`() {
        assertEquals(1.0, assertResultSuccess(chance("""{"conditions": [{"condition": "minecraft:entity_properties", "entity": "this", "predicate": {"type_specific": {"type": "minecraft:fishing_hook", "in_open_water": true}}}]}""")))
        assertEquals(0.0, assertResultSuccess(chance("""{"conditions": [{"condition": "minecraft:entity_properties", "entity": "attacker", "predicate": {"type": "#minecraft:skeletons"}}]}""")))
    }

    @Test
    fun `the player who makes the drop's choices farms the right kind of mob, not the right death`() {
        fun choosing(holder: String) = LootConditions.of(Json.parseToJsonElement(holder)).withChoices()
            .chance(Json.parseToJsonElement(holder), "test.json")
        val variant = """{"condition": {"type": "minecraft:entity_properties", "entity": "this", "predicate": {"minecraft:components": {"minecraft:chicken/variant": "minecraft:cold"}}}}"""
        val size = """{"condition": {"type": "minecraft:entity_properties", "entity": "this", "predicate": {"minecraft:type_specific/cube_mob": {"size": 1}}}}"""
        val skeleton = """{"conditions": [{"condition": "minecraft:entity_properties", "entity": "attacker", "predicate": {"type": "#minecraft:skeletons"}}]}"""
        val riding = """{"condition": {"type": "minecraft:entity_properties", "entity": "this", "predicate": {"minecraft:vehicle": {"minecraft:entity_type": "minecraft:camel_husk"}}}}"""
        val silk = """{"condition": "minecraft:tool/can_silk_touch"}"""

        assertEquals(0.0, assertResultSuccess(chance(variant)), "the baseline player farms no particular variant")
        assertEquals(1.0, assertResultSuccess(choosing(variant)))
        assertEquals(1.0, assertResultSuccess(choosing(size)))
        assertEquals(1.0, assertResultSuccess(choosing(silk)))
        assertEquals(0.0, assertResultSuccess(choosing(skeleton)), "what kills the mob is not a choice")
        assertEquals(0.0, assertResultSuccess(choosing(riding)), "what the mob rides is not a choice")
    }

    @Test
    fun `an unknown condition id fails the file`() {
        assertResultFailure(chance("""{"conditions": [{"condition": "minecraft:weather_check", "raining": true}]}"""))
    }

    @Test
    fun `an unknown named predicate fails the file`() {
        assertResultFailure(chance("""{"condition": "minecraft:tool/can_dig"}"""))
    }

    @Test
    fun `an unknown block state property fails the file`() {
        assertResultFailure(chance("""{"condition": {"type": "minecraft:match_block", "state": {"hatch": "2"}}}"""))
    }

    @Test
    fun `an unknown match_tool predicate fails the file`() {
        assertResultFailure(chance("""{"conditions": [{"condition": "minecraft:match_tool", "predicate": {"items": "minecraft:brush"}}]}"""))
    }

    @Test
    fun `a table's own modifiers run on what its pools drop`() {
        val table = """{"type": "minecraft:block",
            "functions": [{"function": "minecraft:set_count", "count": 3, "add": true}],
            "pools": [{"rolls": 1, "entries": [{"type": "minecraft:item", "name": "minecraft:stick"}]}]}"""
        val parser = LootTableParser(Path.of("/nonexistent"), MinecraftVersion.Release(1, 21, 4))
        val source = assertResultSuccess(runBlocking { parser.parse(Json.parseToJsonElement(table), "test.json") })
        assertEquals(ResourceQuantity.ExpectedYield(4.0), source.producedItems.single().second)
    }
}
