package app.mcorg.data.minecraft.extract.recipe

import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.data.minecraft.extract.ExtractionContext
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The fixtures are 26.3 server-jar files, `data/minecraft/recipe/brewing/`, verbatim apart from the edits named. */
class BrewingRecipeParserTest {

    private fun parse(json: String): Result<ExtractionFailure, ResourceSource> = runBlocking {
        BrewingRecipeParser.parse(Json.parseToJsonElement(json), "brewing/test.json")
    }

    private fun recipe(
        inputItem: String = "minecraft:potion",
        potions: String = "\"minecraft:awkward\"",
        reagent: String = """{ "item": "minecraft:sugar" }""",
        outputItem: String = "minecraft:potion",
        outputPotion: String = "minecraft:swiftness",
    ) = """
        {
          "type": "minecraft:brewing",
          "input": { "item": "$inputItem", "potion_contents": { "potions": $potions } },
          "output": {
            "components": { "minecraft:potion_contents": { "potion": "$outputPotion" } },
            "id": "$outputItem"
          },
          "reagent": $reagent
        }
    """.trimIndent()

    private fun ResourceSource.ids(items: List<Pair<*, ResourceQuantity>>) =
        items.associate { (item, quantity) -> (item as Item).id to quantity }

    @Test
    fun `one potion variant brews into another, three bottles and one reagent per brew`() {
        val source = assertResultSuccess(parse(recipe()))

        assertEquals(ResourceSource.SourceType.RecipeTypes.BREWING, source.type)
        assertEquals(
            mapOf(
                "minecraft:potion/awkward" to ResourceQuantity.ItemQuantity(3),
                "minecraft:sugar" to ResourceQuantity.ItemQuantity(1),
            ),
            source.ids(source.requiredItems),
        )
        assertEquals(mapOf("minecraft:potion/swiftness" to ResourceQuantity.ItemQuantity(3)), source.ids(source.producedItems))
    }

    @Test
    fun `gunpowder turns a potion into the splash potion of the same kind`() {
        // potion_oozing_gunpowder.json
        val source = assertResultSuccess(
            parse(
                recipe(
                    potions = "\"minecraft:oozing\"",
                    reagent = """{ "item": "minecraft:gunpowder" }""",
                    outputItem = "minecraft:splash_potion",
                    outputPotion = "minecraft:oozing",
                )
            )
        )
        assertEquals(setOf("minecraft:potion/oozing", "minecraft:gunpowder"), source.ids(source.requiredItems).keys)
        assertEquals(setOf("minecraft:splash_potion/oozing"), source.ids(source.producedItems).keys)
    }

    @Test
    fun `dragon's breath turns a splash potion into a lingering one`() {
        // splash_potion_oozing_dragon_breath.json
        val source = assertResultSuccess(
            parse(
                recipe(
                    inputItem = "minecraft:splash_potion",
                    potions = "\"minecraft:oozing\"",
                    reagent = """{ "item": "minecraft:dragon_breath" }""",
                    outputItem = "minecraft:lingering_potion",
                    outputPotion = "minecraft:oozing",
                )
            )
        )
        assertEquals(setOf("minecraft:splash_potion/oozing", "minecraft:dragon_breath"), source.ids(source.requiredItems).keys)
        assertEquals(setOf("minecraft:lingering_potion/oozing"), source.ids(source.producedItems).keys)
    }

    @Test
    fun `a list of input potions fails rather than picking one`() {
        val failure = assertResultFailure(parse(recipe(potions = """["minecraft:awkward", "minecraft:water"]""")))
        assertIs<ExtractionFailure.Multiple>(failure)
        assertIs<ExtractionFailure.JsonFailure.UnsupportedType>(failure.failures.single())
    }

    @Test
    fun `a potion tag as input fails`() {
        val failure = assertResultFailure(parse(recipe(potions = "\"#minecraft:brewable\"")))
        assertIs<ExtractionFailure.Multiple>(failure)
        assertIs<ExtractionFailure.JsonFailure.UnsupportedType>(failure.failures.single())
    }

    @Test
    fun `a reagent that is a tag fails`() {
        val failure = assertResultFailure(parse(recipe(reagent = """{ "item": "#minecraft:brewing_fuel" }""")))
        assertIs<ExtractionFailure.Multiple>(failure)
    }

    @Test
    fun `an output with no potion fails`() {
        val json = recipe().replace(""""minecraft:potion_contents": { "potion": "minecraft:swiftness" }""", """"minecraft:custom_name": "x"""")
        assertIs<ExtractionFailure.Multiple>(assertResultFailure(parse(json)))
    }

    @Test
    fun `an output key the parser does not read fails rather than vanishing`() {
        val json = recipe().replace(""""id": "minecraft:potion"""", """"id": "minecraft:potion", "count": 2""")
        assertIs<ExtractionFailure.JsonFailure.UnsupportedType>(assertResultFailure(parse(json)))
    }

    @Test
    fun `a base that holds no potion fails`() {
        val failure = assertResultFailure(parse(recipe(inputItem = "minecraft:tipped_arrow")))
        assertIs<ExtractionFailure.JsonFailure.UnknownValue>(failure)
    }

    private val v26_3 = MinecraftVersion.Release(26, 3, 0)

    private fun context(itemIds: Set<String>) =
        ExtractionContext(v26_3, Path.of("/nonexistent"), emptyMap(), emptyMap(), itemIds)

    @Test
    fun `a brew naming a variant the version lacks fails the version`() {
        val brew = assertResultSuccess(parse(recipe()))
        val result = ExtractRecipesStep.checkBrewingVariants(
            listOf(brew),
            context(setOf("minecraft:potion/awkward", "minecraft:sugar")),
        )
        assertEquals(
            ExtractionFailure.UnknownBrewingVariants(v26_3, listOf("minecraft:potion/swiftness")),
            assertResultFailure(result),
        )
    }

    @Test
    fun `a brew whose variants all exist passes untouched`() {
        val brew = assertResultSuccess(parse(recipe()))
        val sources = listOf(brew)
        assertEquals(
            sources,
            assertResultSuccess(
                ExtractRecipesStep.checkBrewingVariants(
                    sources,
                    context(setOf("minecraft:potion/awkward", "minecraft:potion/swiftness", "minecraft:sugar")),
                )
            ),
        )
    }
}
