package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The fixtures are cut from the 26.3 and 26.4-rc-1 server jars' `data/minecraft/block_transformer/`
 * files (fetched 2026-12-04), keeping one or two rules of each shape.
 */
class BlockTransformersTest {

    private val v26_2 = MinecraftVersion.Release(major = 26, minor = 2, patch = 0)
    private val v26_3 = MinecraftVersion.Release(major = 26, minor = 3, patch = 0)

    private val tags = mapOf(
        "minecraft:turns_into_farmland" to listOf("minecraft:grass_block", "minecraft:dirt_path", "minecraft:dirt"),
        "minecraft:turns_into_dirt_path" to listOf("minecraft:grass_block", "minecraft:dirt", "minecraft:podzol"),
    )

    private val resolver = BlockTransformers.BlockTagResolver { Result.success(tags.getValue(it)) }

    private fun parse(carrier: String, json: String) =
        BlockTransformers.parse(carrier, Json.parseToJsonElement(json), resolver)

    private fun transforms(carrier: String, json: String): List<BlockTransformers.Transform> =
        when (val r = parse(carrier, json)) {
            is Result.Success -> r.value
            is Result.Failure -> error("expected success, got ${r.error}")
        }

    private fun failure(carrier: String, json: String): ExtractionFailure =
        when (val r = parse(carrier, json)) {
            is Result.Success -> error("expected failure, got ${r.value}")
            is Result.Failure -> r.error
        }

    private fun strip(from: String, to: String) = """
        { "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:$from" },
          "then": { "type": "minecraft:copy_properties", "source": { "id": "minecraft:$to", "properties": { "axis": "y" } } } }
    """

    private val axe = """
        [
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              ${strip("oak_wood", "stripped_oak_wood")}, ${strip("oak_log", "stripped_oak_log")}
            ] },
            "item_damage_per_use": 1, "sound": "minecraft:item.axe.strip" },
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              { "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:exposed_copper" },
                "then": { "type": "minecraft:copy_properties", "source": { "id": "minecraft:copper_block" } } }
            ] },
            "item_damage_per_use": 1, "particle": "scrape", "sound": "minecraft:item.axe.scrape" },
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              { "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:waxed_copper_block" },
                "then": { "type": "minecraft:copy_properties", "source": { "id": "minecraft:copper_block" } } }
            ] },
            "consume_on_use": false, "item_damage_per_use": 1, "particle": "wax_off", "sound": "minecraft:item.axe.wax_off" }
        ]
    """

    private val hoe = """
        [
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              { "if_true": { "type": "minecraft:all_of", "predicates": [
                  { "type": "minecraft:matching_block_tag", "tag": "minecraft:turns_into_farmland" },
                  { "type": "minecraft:matching_block_tag", "offset": [0, 1, 0], "tag": "minecraft:air" } ] },
                "then": { "id": "minecraft:farmland", "properties": { "moisture": "0" } } },
              { "if_true": { "type": "minecraft:all_of", "predicates": [
                  { "type": "minecraft:matching_blocks", "blocks": "minecraft:coarse_dirt" },
                  { "type": "minecraft:matching_block_tag", "offset": [0, 1, 0], "tag": "minecraft:air" } ] },
                "then": { "id": "minecraft:dirt" } }
            ] },
            "disallowed_faces": ["down"], "item_damage_per_use": 1, "sound": "minecraft:item.hoe.till" },
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              { "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:rooted_dirt" },
                "then": { "id": "minecraft:dirt" } }
            ] },
            "drop_strategy": "clicked_face", "item_damage_per_use": 1, "loot": "minecraft:till/rooted_dirt",
            "sound": "minecraft:item.hoe.till" }
        ]
    """

    private val shovel = """
        [
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              { "if_true": { "type": "minecraft:all_of", "predicates": [
                  { "type": "minecraft:matching_block_tag", "tag": "minecraft:turns_into_dirt_path" },
                  { "type": "minecraft:matching_block_tag", "offset": [0, 1, 0], "tag": "minecraft:air" } ] },
                "then": { "id": "minecraft:dirt_path" } }
            ] },
            "disallowed_faces": ["down"], "item_damage_per_use": 1, "sound": "minecraft:item.shovel.flatten" }
        ]
    """

    /** 26.4-rc-1's waxing, which no item carries yet. */
    private val honeycomb = """
        [
          { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
              { "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:copper_block" },
                "then": { "type": "minecraft:copy_properties", "source": { "id": "minecraft:waxed_copper_block" } } }
            ] },
            "item_damage_per_use": 1, "particle": "wax_on", "sound": "minecraft:item.honeycomb.wax_on" }
        ]
    """

    // --- parse ---------------------------------------------------------------------------------

    @Test
    fun `an axe strip rule is one input block and one output block`() {
        val t = transforms("axe", axe)
        assertEquals(
            listOf(
                BlockTransformers.Transform("axe", "minecraft:oak_wood", "minecraft:stripped_oak_wood", null),
                BlockTransformers.Transform("axe", "minecraft:oak_log", "minecraft:stripped_oak_log", null),
            ),
            t,
        )
    }

    @Test
    fun `scraping and wax-off are left to MCO-314`() {
        val t = transforms("axe", axe)
        assertTrue(t.none { it.input.contains("copper") || it.output.contains("copper") }, "no copper rule: $t")
    }

    @Test
    fun `a tag input expands to one transform per member, and the air-above test is a condition, not an input`() {
        val farmland = transforms("hoe", hoe).filter { it.output == "minecraft:farmland" }
        assertEquals(
            listOf("minecraft:grass_block", "minecraft:dirt_path", "minecraft:dirt"),
            farmland.map { it.input },
        )
        assertTrue(farmland.none { it.input == "minecraft:air" })
    }

    @Test
    fun `the shovel makes a path from each block its tag names`() {
        assertEquals(
            listOf("minecraft:grass_block", "minecraft:dirt", "minecraft:podzol"),
            transforms("shovel", shovel).map { it.input },
        )
    }

    @Test
    fun `a block-state then and an entry's loot table are both read`() {
        val t = transforms("hoe", hoe)
        assertEquals(BlockTransformers.Transform("hoe", "minecraft:coarse_dirt", "minecraft:dirt", null), t.single { it.input == "minecraft:coarse_dirt" })
        assertEquals(BlockTransformers.Transform("hoe", "minecraft:rooted_dirt", "minecraft:dirt", "minecraft:till/rooted_dirt"), t.single { it.input == "minecraft:rooted_dirt" })
    }

    @Test
    fun `a block named twice keeps its first rule, as the game does`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                ${strip("oak_log", "stripped_oak_log")}, ${strip("oak_log", "oak_planks")} ] } } ]
        """
        assertEquals("minecraft:stripped_oak_log", transforms("axe", json).single().output)
    }

    @Test
    fun `a block named in two entries keeps the first entry's rule`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [ ${strip("oak_log", "stripped_oak_log")} ] } },
              { "block_state_provider": { "type": "minecraft:rule_based", "rules": [ ${strip("oak_log", "oak_planks")} ] } } ]
        """
        assertEquals("minecraft:stripped_oak_log", transforms("axe", json).single().output)
    }

    @Test
    fun `an entry key the parser does not know fails the version, so a renamed loot is loud`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [ ${strip("rooted_dirt", "dirt")} ] },
                "drops": "minecraft:till/rooted_dirt" } ]
        """
        val failure = failure("hoe", json)
        assertIs<ExtractionFailure.JsonFailure.UnknownValue>(failure)
        assertEquals("drops", failure.value)
    }

    @Test
    fun `a predicate that is not an object is reported as itself, not as its all_of`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                { "if_true": { "type": "minecraft:all_of", "predicates": [ "minecraft:dirt" ] },
                  "then": { "id": "minecraft:farmland" } } ] } } ]
        """
        val failure = failure("hoe", json)
        assertIs<ExtractionFailure.JsonFailure.NotAnObject>(failure)
        assertEquals(Json.parseToJsonElement("\"minecraft:dirt\""), failure.json)
    }

    @Test
    fun `a missing block tag fails as a missing file, not as a parse error in the transformer`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                { "if_true": { "type": "minecraft:matching_block_tag", "tag": "minecraft:renamed" },
                  "then": { "id": "minecraft:farmland" } } ] } } ]
        """
        val missing = ExtractionFailure.MissingFile("tags/block/renamed.json", v26_3)
        val result = BlockTransformers.parse("hoe", Json.parseToJsonElement(json)) { Result.failure(missing) }
        assertEquals(missing, (result as Result.Failure).error)
    }

    @Test
    fun `a rule that only tests a neighbour has no input and is skipped`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                { "if_true": { "type": "minecraft:matching_block_tag", "offset": [0, 1, 0], "tag": "minecraft:air" },
                  "then": { "id": "minecraft:dirt_path" } },
                ${strip("oak_log", "stripped_oak_log")} ] } } ]
        """
        assertEquals(listOf("minecraft:oak_log"), transforms("axe", json).map { it.input })
    }

    @Test
    fun `an unknown predicate type fails the version`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                { "if_true": { "type": "minecraft:matching_fluids", "fluids": "minecraft:water" },
                  "then": { "id": "minecraft:mud" } } ] } } ]
        """
        assertIs<ExtractionFailure.JsonFailure.UnknownValue>(failure("axe", json))
    }

    @Test
    fun `an unknown provider type fails the version`() {
        val json = """[ { "block_state_provider": { "type": "minecraft:simple_state_provider", "state": { "Name": "minecraft:dirt" } } } ]"""
        assertIs<ExtractionFailure.JsonFailure.UnknownValue>(failure("axe", json))
    }

    @Test
    fun `an unknown then type fails the version`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                { "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:oak_log" },
                  "then": { "type": "minecraft:randomized", "states": [] } } ] } } ]
        """
        assertIs<ExtractionFailure.JsonFailure.UnknownValue>(failure("axe", json))
    }

    @Test
    fun `two input predicates in one rule fail rather than pick one`() {
        val json = """
            [ { "block_state_provider": { "type": "minecraft:rule_based", "rules": [
                { "if_true": { "type": "minecraft:all_of", "predicates": [
                    { "type": "minecraft:matching_blocks", "blocks": "minecraft:dirt" },
                    { "type": "minecraft:matching_blocks", "blocks": "minecraft:grass_block" } ] },
                  "then": { "id": "minecraft:farmland" } } ] } } ]
        """
        assertIs<ExtractionFailure.JsonFailure.UnsupportedType>(failure("hoe", json))
    }

    // --- read: the folder ----------------------------------------------------------------------

    private fun writeFolder(root: Path, files: Map<String, String>) {
        val dir = root.resolve("block_transformer").createDirectories()
        files.forEach { (name, json) -> dir.resolve("$name.json").writeText(json) }
    }

    private fun read(version: MinecraftVersion.Release, root: Path) =
        runBlocking { BlockTransformers.read(version, root, resolver) }

    @Test
    fun `a transformer file nobody decided on fails the version`(@TempDir root: Path) {
        writeFolder(root, mapOf("axe" to axe, "hoe" to hoe, "shovel" to shovel, "honeycomb" to honeycomb, "brush" to shovel))
        assertEquals(
            ExtractionFailure.UnexpectedFiles("block_transformer", listOf("brush"), v26_3),
            (read(v26_3, root) as Result.Failure).error,
        )
    }

    @Test
    fun `from 26_3 a missing folder fails the version`(@TempDir root: Path) {
        assertEquals(ExtractionFailure.MissingFile("block_transformer/", v26_3), (read(v26_3, root) as Result.Failure).error)
    }

    @Test
    fun `honeycomb is never read, so no waxed block gains a source`(@TempDir root: Path) {
        writeFolder(root, mapOf("axe" to axe, "hoe" to hoe, "shovel" to shovel, "honeycomb" to honeycomb))

        val t = (read(v26_3, root) as Result.Success).value
        assertTrue(t.none { it.output.startsWith("minecraft:waxed_") }, "a waxed block gained a source: $t")
        assertTrue(t.none { it.carrier == "honeycomb" })
        assertEquals(setOf("axe", "hoe", "shovel"), t.map { it.carrier }.toSet())
    }

    @Test
    fun `before 26_3 there is nothing to read, and no folder is expected`(@TempDir root: Path) {
        assertEquals(emptyList(), (read(v26_2, root) as Result.Success).value)
    }

    @Test
    fun `from 26_3 a missing carrier file fails the version`(@TempDir root: Path) {
        writeFolder(root, mapOf("axe" to axe, "shovel" to shovel))
        val failure = (read(v26_3, root) as Result.Failure).error
        assertEquals(ExtractionFailure.MissingFile("block_transformer/hoe.json", v26_3), failure)
    }

    @Test
    fun `block tags are read from tags-block with nested tags expanded`(@TempDir root: Path) {
        val dir = root.resolve("tags/block").createDirectories()
        dir.resolve("turns_into_farmland.json").writeText("""{ "values": ["minecraft:grass_block", "#minecraft:dirtish"] }""")
        dir.resolve("dirtish.json").writeText("""{ "values": ["minecraft:dirt", { "id": "minecraft:dirt_path", "required": false }] }""")

        assertEquals(
            listOf("minecraft:grass_block", "minecraft:dirt", "minecraft:dirt_path"),
            (BlockTransformers.blockTagMembers(v26_3, root, "minecraft:turns_into_farmland") as Result.Success).value,
        )
    }

    @Test
    fun `a block tag that is not in the jar is a missing file`(@TempDir root: Path) {
        root.resolve("tags/block").createDirectories()
        assertEquals(
            ExtractionFailure.MissingFile("tags/block/turns_into_farmland.json", v26_3),
            (BlockTransformers.blockTagMembers(v26_3, root, "minecraft:turns_into_farmland") as Result.Failure).error,
        )
    }

    // --- toSources -----------------------------------------------------------------------------

    private val tillLoot = ResourceSource(
        type = SourceType.LootTypes.BLOCK_INTERACT,
        filename = "till/rooted_dirt.json",
        producedItems = listOf(Item("minecraft:hanging_roots", "Hanging Roots") to ResourceQuantity.ItemQuantity(1)),
    )
    private val otherLoot = ResourceSource(
        type = SourceType.LootTypes.BLOCK,
        filename = "blocks/dirt.json",
        producedItems = listOf(Item("minecraft:dirt", "Dirt") to ResourceQuantity.ItemQuantity(1)),
    )
    private val registry = setOf(
        "minecraft:oak_log", "minecraft:stripped_oak_log", "minecraft:rooted_dirt", "minecraft:dirt", "minecraft:hanging_roots",
    )

    private fun toSources(transforms: List<BlockTransformers.Transform>, itemIds: Set<String> = registry) =
        (BlockTransformers.toSources(v26_3, transforms, listOf(tillLoot, otherLoot), itemIds) as Result.Success).value

    @Test
    fun `a transform becomes an in-world transform source consuming its input block`() {
        val (sources, _) = toSources(listOf(BlockTransformers.Transform("axe", "minecraft:oak_log", "minecraft:stripped_oak_log", null)))
        val source = sources.single()
        assertEquals(SourceType.MechanicTypes.IN_WORLD_TRANSFORM, source.type)
        assertEquals("block_transformer/axe/oak_log.json", source.filename)
        assertEquals(listOf("minecraft:oak_log"), source.requiredItems.map { it.first.id })
        assertEquals(listOf("minecraft:stripped_oak_log"), source.producedItems.map { it.first.id })
        assertEquals(ResourceQuantity.ItemQuantity(1), source.producedItems.single().second)
    }

    @Test
    fun `a transformer's loot table is folded into it, and no longer stands alone`() {
        val (sources, loot) = toSources(listOf(BlockTransformers.Transform("hoe", "minecraft:rooted_dirt", "minecraft:dirt", "minecraft:till/rooted_dirt")))
        assertEquals(listOf("minecraft:dirt", "minecraft:hanging_roots"), sources.single().producedItems.map { it.first.id })
        assertEquals(listOf("blocks/dirt.json"), loot.map { it.filename }, "the till table alone would be hanging roots for nothing")
    }

    @Test
    fun `a loot table that is not extracted fails the version`() {
        val result = BlockTransformers.toSources(
            v26_3,
            listOf(BlockTransformers.Transform("hoe", "minecraft:rooted_dirt", "minecraft:dirt", "minecraft:till/nothing")),
            listOf(otherLoot),
            registry,
        )
        assertEquals(ExtractionFailure.MissingFile("loot_table/till/nothing.json", v26_3), (result as Result.Failure).error)
    }

    @Test
    fun `a source naming an id the version lacks is dropped`() {
        val (sources, _) = toSources(
            listOf(BlockTransformers.Transform("axe", "minecraft:oak_log", "minecraft:stripped_oak_log", null)),
            itemIds = registry - "minecraft:stripped_oak_log",
        )
        assertEquals(emptyList(), sources)
    }

    @Test
    fun `a loot table stays when the transform that named it was filtered out`() {
        val (sources, loot) = toSources(
            listOf(BlockTransformers.Transform("hoe", "minecraft:rooted_dirt", "minecraft:dirt", "minecraft:till/rooted_dirt")),
            itemIds = registry - "minecraft:rooted_dirt",
        )
        assertEquals(emptyList(), sources)
        assertEquals(listOf("till/rooted_dirt.json", "blocks/dirt.json"), loot.map { it.filename }, "hanging roots must keep a source")
    }
}
