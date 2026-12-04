package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.ItemFacts
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The three layouts the data generator has written item components in, and the fixed table for
 * the versions before it wrote any (MCO-706). Each shape here is the real one, cut down from the
 * reports of 1.20.5, 1.21.11 and 26.3.
 */
class ItemFactsLoaderTest {

    @TempDir
    lateinit var reports: Path

    private val v1_18 = MinecraftVersion.release(18, 0)
    private val v1_20_4 = MinecraftVersion.release(20, 4)
    private val v1_20_5 = MinecraftVersion.release(20, 5)
    private val v1_21_11 = MinecraftVersion.release(21, 11)
    private val v26_3 = MinecraftVersion.Release(major = 26, minor = 3, patch = 0)

    @Test
    fun `1_20_5 reads items json whose components are a list of type and value`() {
        registries("minecraft:egg", "minecraft:water_bucket")
        reports.resolve("items.json").writeText(
            """
            {
              "minecraft:egg": { "components": [
                { "type": "minecraft:max_stack_size", "value": 16 },
                { "type": "minecraft:rarity", "value": "common" }
              ] },
              "minecraft:water_bucket": { "components": [ { "type": "minecraft:max_stack_size", "value": 1 } ] }
            }
            """.trimIndent()
        )

        val facts = loaded(v1_20_5)

        assertEquals(mapOf("minecraft:egg" to 16, "minecraft:water_bucket" to 1), facts.maxStackSize)
    }

    @Test
    fun `1_21 to 1_21_x read items json whose components are an object`() {
        registries("minecraft:egg", "minecraft:white_shulker_box")
        reports.resolve("items.json").writeText(
            """
            {
              "minecraft:egg": { "components": { "minecraft:max_stack_size": 16, "minecraft:lore": [] } },
              "minecraft:white_shulker_box": { "components": { "minecraft:max_stack_size": 1 } }
            }
            """.trimIndent()
        )

        assertEquals(mapOf("minecraft:egg" to 16, "minecraft:white_shulker_box" to 1), loaded(v1_21_11).maxStackSize)
    }

    @Test
    fun `26_x reads one component file per item`() {
        registries("minecraft:egg", "minecraft:stone")
        val dir = reports.resolve("minecraft/components/item").createDirectories()
        dir.resolve("egg.json").writeText("""{ "components": { "minecraft:max_stack_size": 16 } }""")
        dir.resolve("stone.json").writeText("""{ "components": { "minecraft:max_stack_size": 64 } }""")

        assertEquals(mapOf("minecraft:egg" to 16, "minecraft:stone" to 64), loaded(v26_3).maxStackSize)
    }

    @Test
    fun `the layout is chosen by version, so a 26_x version with only items json fails`() {
        registries("minecraft:egg")
        reports.resolve("items.json").writeText("""{ "minecraft:egg": { "components": { "minecraft:max_stack_size": 16 } } }""")

        val failure = failed(v26_3)

        assertEquals(ExtractionFailure.MissingFile("minecraft/components/item/", v26_3), failure)
    }

    @Test
    fun `a generated version without items json fails`() {
        registries("minecraft:egg")

        assertEquals(ExtractionFailure.MissingFile("items.json", v1_21_11), failed(v1_21_11))
    }

    @Test
    fun `an item with no stack size fails the version and is never defaulted to 64`() {
        registries("minecraft:egg", "minecraft:mystery")
        reports.resolve("items.json").writeText(
            """
            {
              "minecraft:egg": { "components": { "minecraft:max_stack_size": 16 } },
              "minecraft:mystery": { "components": { "minecraft:rarity": "common" } }
            }
            """.trimIndent()
        )

        assertEquals(ExtractionFailure.MissingStackSize(v1_21_11, listOf("minecraft:mystery")), failed(v1_21_11))
    }

    @Test
    fun `a registry item absent from items json fails the version`() {
        registries("minecraft:egg", "minecraft:not_reported")
        reports.resolve("items.json").writeText("""{ "minecraft:egg": { "components": { "minecraft:max_stack_size": 16 } } }""")

        assertEquals(ExtractionFailure.MissingStackSize(v1_21_11, listOf("minecraft:not_reported")), failed(v1_21_11))
    }

    @Test
    fun `a version without registries json fails`() {
        assertEquals(ExtractionFailure.MissingFile("registries.json", v1_21_11), failed(v1_21_11))
    }

    @Test
    fun `versions before 1_20_5 take stack sizes from the fixed table`() {
        // Real 1.18 ids, including `grass` and `scute`, which 1.20.5 renamed.
        registries("minecraft:egg", "minecraft:water_bucket", "minecraft:white_shulker_box", "minecraft:grass", "minecraft:scute")

        val facts = loaded(v1_18)

        assertEquals(
            mapOf(
                "minecraft:egg" to 16,
                "minecraft:water_bucket" to 1,
                "minecraft:white_shulker_box" to 1,
                "minecraft:grass" to 64,
                "minecraft:scute" to 64,
            ),
            facts.maxStackSize,
        )
    }

    @Test
    fun `a table version's registry item missing from the table fails the version`() {
        registries("minecraft:egg", "minecraft:not_in_the_table")

        assertEquals(ExtractionFailure.MissingStackSize(v1_20_4, listOf("minecraft:not_in_the_table")), failed(v1_20_4))
    }

    @Test
    fun `the fixed table holds the values the issue checks and the one PrismarineJS got wrong`() {
        val table = ItemFactsLoader.fixedTable

        assertEquals(1317, table.size)
        assertEquals(16, table["minecraft:egg"])
        assertEquals(1, table["minecraft:white_shulker_box"])
        assertEquals(1, table["minecraft:water_bucket"])
        assertEquals(1, table["minecraft:warped_fungus_on_a_stick"], "settled on the wiki: stackable = No")
        assertEquals(64, table["minecraft:pottery_shard_archer"], "1.19.4's id for the archer pottery sherd")
        assertTrue(table.values.all { it in setOf(1, 16, 64) })
    }

    @Test
    fun `only registry items are kept, so a catalog id outside the registry has no stack size`() {
        registries("minecraft:oak_sign")
        reports.resolve("items.json").writeText("""{ "minecraft:oak_sign": { "components": { "minecraft:max_stack_size": 16 } } }""")

        val facts = loaded(v1_21_11)

        assertTrue(facts.isItem("minecraft:oak_sign"))
        assertEquals(false, facts.isItem("minecraft:oak_wall_sign"))
        assertNull(facts.maxStackSizeOf("minecraft:oak_wall_sign"))
        assertEquals(16, facts.maxStackSizeOf("minecraft:oak_sign"))
    }

    @Test
    fun `a stack size outside 1 to 99 fails rather than being stored`() {
        registries("minecraft:egg")
        reports.resolve("items.json").writeText("""{ "minecraft:egg": { "components": { "minecraft:max_stack_size": 0 } } }""")

        assertIs<ExtractionFailure.ItemExtractionFailed>(failed(v1_21_11))
    }

    private fun registries(vararg itemIds: String) {
        val entries = itemIds.mapIndexed { i, id -> "\"$id\": { \"protocol_id\": $i }" }.joinToString(",\n")
        reports.resolve("registries.json").writeText(
            """
            {
              "minecraft:block": { "entries": { "minecraft:oak_wall_sign": { "protocol_id": 0 } } },
              "minecraft:item": { "default": "minecraft:air", "protocol_id": 7, "entries": { $entries } }
            }
            """.trimIndent()
        )
    }

    private fun loaded(version: MinecraftVersion.Release): ItemFacts =
        when (val result = runBlocking { ItemFactsLoader.load(version, reports) }) {
            is Result.Success -> result.value
            is Result.Failure -> throw AssertionError("expected item facts for $version, got ${result.error}")
        }

    private fun failed(version: MinecraftVersion.Release): ExtractionFailure =
        when (val result = runBlocking { ItemFactsLoader.load(version, reports) }) {
            is Result.Success -> throw AssertionError("expected $version to fail, got ${result.value}")
            is Result.Failure -> result.error
        }
}
