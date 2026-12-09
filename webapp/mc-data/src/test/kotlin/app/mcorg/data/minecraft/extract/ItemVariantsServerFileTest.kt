package app.mcorg.data.minecraft.extract

import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** MCO-444 against every cached version's real data: what variants are, and what makes them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ItemVariantsServerFileTest : ServerFileTest() {

    private fun sources(version: MinecraftVersion.Release): List<ResourceSource> = runBlocking {
        when (val result = ExtractResourceSources.process(contextFor(version))) {
            is Result.Success -> result.value
            is Result.Failure -> fail("extraction of $version failed: ${result.error}")
        }
    }

    @ParameterizedTest
    @MethodSource("getVersions")
    fun `every variant a source names is in the version's catalog, with a name`(version: MinecraftVersion.Release) {
        val context = contextFor(version)
        val named = sources(version)
            .flatMap { it.requiredItems + it.producedItems }
            .map { it.first }
            .filter { it !is MinecraftTag && ItemVariant.isVariant(it.id) }
        val unknown = named.filter { it.id !in context.itemIds }.map { it.id }.distinct()
        assertTrue(unknown.isEmpty(), "$version: sources name variants the catalog lacks: $unknown")
        assertTrue(named.all { !it.name.startsWith("minecraft:") }, "$version: a variant was left unnamed")
    }

    @ParameterizedTest
    @MethodSource("getVersions")
    fun `buried treasure's potions are water breathing, set on the pool rather than the entry`(version: MinecraftVersion.Release) {
        val treasure = sources(version).single { it.filename == "chests/buried_treasure.json" }
        val potions = treasure.producedItems.map { it.first.id }.filter { ItemVariant.baseOf(it) == ItemVariant.POTION || it == ItemVariant.POTION }
        assertEquals(listOf("minecraft:potion/water_breathing"), potions, "$version")
    }

    @ParameterizedTest
    @MethodSource("getVersions")
    fun `the done criteria's potions exist in every version that has their effects`(version: MinecraftVersion.Release) {
        val context = contextFor(version)
        // Oozing and infestation arrived in 1.21; every version has the witch's four.
        if (version >= MinecraftVersion.release(21, 0)) {
            assertEquals("Splash Potion of Oozing (Item)", context.nameOf("minecraft:splash_potion/oozing"))
            assertEquals("Splash Potion of Infestation (Item)", context.nameOf("minecraft:splash_potion/infested"))
        }
        listOf("healing", "fire_resistance", "swiftness", "water_breathing").forEach { potion ->
            assertTrue("minecraft:potion/$potion" in context.itemIds, "$version: a witch farm's $potion potion")
        }
    }
}
