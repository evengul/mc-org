package app.mcorg.data.minecraft.extract

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.fail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MCO-711 against the real 26.2 and 26.3 jars, through [ExtractResourceSources] — the wiring the
 * unit tests cannot see: which loot table survives, whether a synthetic twin remains, and whether
 * the transforms are named.
 */
class BlockTransformersServerFileTest : ServerFileTest() {

    private val v26_2 = MinecraftVersion.Release(major = 26, minor = 2, patch = 0)
    private val v26_3 = MinecraftVersion.Release(major = 26, minor = 3, patch = 0)

    private fun sources(version: MinecraftVersion.Release): List<ResourceSource> = runBlocking {
        when (val result = ExtractResourceSources.process(contextFor(version))) {
            is Result.Success -> result.value
            is Result.Failure -> fail("extraction of $version failed: ${result.error}")
        }
    }

    @Test
    fun `26_3 takes its tool transforms from the jar, and folds the till loot table into the hoe`() {
        val sources = sources(v26_3)
        val transforms = sources.filter { it.filename.startsWith("block_transformer/") }

        assertEquals(36, transforms.size, "25 strips, 3 farmland, coarse and rooted dirt, 6 paths: ${transforms.map { it.filename }}")
        assertTrue(transforms.all { it.type == SourceType.MechanicTypes.IN_WORLD_TRANSFORM })
        assertTrue(sources.none { SyntheticSources.isToolTransform(it.filename) }, "a synthetic twin survived on 26.3")
        assertTrue(sources.none { it.filename == "till/rooted_dirt.json" }, "the till table must not also stand alone")

        val strip = transforms.single { it.filename == "block_transformer/axe/oak_log.json" }
        assertEquals("minecraft:stripped_oak_log", strip.producedItems.single().first.id)
        assertEquals(
            contextFor(v26_3).nameOf("minecraft:stripped_oak_log"),
            strip.producedItems.single().first.name,
            "transforms are named like every other source",
        )
        assertTrue(strip.producedItems.single().first.name.isNotBlank())

        val rooted = transforms.single { it.filename == "block_transformer/hoe/rooted_dirt.json" }
        assertEquals(listOf("minecraft:dirt", "minecraft:hanging_roots"), rooted.producedItems.map { it.first.id })

        assertEquals(
            setOf("grass_block", "dirt", "podzol", "coarse_dirt", "mycelium", "rooted_dirt").map { "minecraft:$it" }.toSet(),
            transforms.filter { it.producedItems.first().first.id == "minecraft:dirt_path" }
                .map { it.requiredItems.single().first.id }.toSet(),
        )
        assertTrue(
            transforms.none { s -> (s.producedItems + s.requiredItems).any { it.first.id.contains("copper") } },
            "scrape and wax-off are MCO-314's",
        )
    }

    @Test
    fun `26_2 keeps its synthetic tool transforms and has no block transformers`() {
        val sources = sources(v26_2)
        assertTrue(sources.none { it.filename.startsWith("block_transformer/") })
        assertEquals(14, sources.count { SyntheticSources.isToolTransform(it.filename) })
    }
}
