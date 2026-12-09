package app.mcorg.data.minecraft.extract.recipe

import app.mcorg.data.minecraft.extract.getResult
import app.mcorg.data.minecraft.extract.objectResult
import app.mcorg.data.minecraft.extract.primitiveResult
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Parses `minecraft:brewing`, the datapack form brewing took in 26.3 (MCO-568). Before 26.3
 * brewing was game code and no version's data has it.
 *
 * ```
 * {
 *   "type": "minecraft:brewing",
 *   "input":   { "item": "minecraft:potion", "potion_contents": { "potions": "minecraft:awkward" } },
 *   "reagent": { "item": "minecraft:sugar" },
 *   "output":  { "id": "minecraft:potion",
 *                "components": { "minecraft:potion_contents": { "potion": "minecraft:swiftness" } } }
 * }
 * ```
 *
 * Every potion shares one registry item, so the input and output are read as the variant ids
 * [ItemVariant] gives them (`minecraft:potion/awkward` -> `minecraft:potion/swiftness`); written
 * against the base ids this would be a self-loop. The input and output base can differ: 90 of
 * 26.3's 279 turn a potion into a splash potion (gunpowder) or a splash potion into a lingering
 * one (dragon's breath).
 *
 * **One source is one brew:** a stand holds three bottles and spends one reagent on however many
 * it holds, so 3 input + 1 reagent -> 3 output. Brewing one bottle wastes the reagent's other two
 * thirds, which is what a player does too, and quantification ceils to whole brews.
 *
 * **Fuel is not an input.** One blaze powder fuels twenty brews, 1/60 of a powder per bottle, and
 * a consumed count is a whole number. Furnace fuel is not charged either; the stand's blaze rod is
 * a tool, by the same rule as the buckets in `SyntheticSources`.
 *
 * Fail-fast on anything else: a potion list or tag in `potions`, a reagent that is not a single
 * item, or an output with no single potion. All 279 (26.3) and 292 (26.4) recipes have the shape
 * above. The variant ids are checked against the version's catalog in [ExtractRecipesStep], which
 * fails the version on one it lacks rather than dropping the recipe.
 */
object BrewingRecipeParser {
    const val BOTTLES_PER_BREW = 3

    suspend fun parse(json: JsonElement, filename: String): Result<ExtractionFailure, ResourceSource> {
        val root = json.objectResult(filename)
        val input = root.flatMap { it.getResult("input", filename) }.flatMap { it.objectResult(filename) }
        val inputBase = input.flatMap { it.getResult("item", filename) }.flatMap { it.primitiveResult(filename) }
        val inputPotion = input.flatMap { it.getResult("potion_contents", filename) }
            .flatMap { it.objectResult(filename) }
            .flatMap { it.getResult("potions", filename) }
            .flatMap { singleId(it, "potions", filename) }
        val reagent = root.flatMap { it.getResult("reagent", filename) }
            .flatMap { it.objectResult(filename) }
            .flatMap { it.getResult("item", filename) }
            .flatMap { singleId(it, "reagent.item", filename) }
        val output = root.flatMap { it.getResult("output", filename) }.flatMap { it.objectResult(filename) }
        val outputBase = output.flatMap { it.getResult("id", filename) }.flatMap { it.primitiveResult(filename) }
        val outputPotion = output.flatMap { it.getResult("components", filename) }
            .flatMap { it.objectResult(filename) }
            .flatMap { it.getResult("minecraft:potion_contents", filename) }
            .flatMap { it.objectResult(filename) }
            .flatMap { it.getResult("potion", filename) }
            .flatMap { singleId(it, "potion", filename) }

        val failures = listOf(inputBase, inputPotion, reagent, outputBase, outputPotion)
            .mapNotNull { (it as? Result.Failure)?.error }
        if (failures.isNotEmpty()) return Result.failure(ExtractionFailure.Multiple(failures))

        // A key this parser does not read would otherwise vanish without failing anything, and a
        // `count` would leave every such brew stored at three bottles.
        val unread = output.getOrThrow().keys - setOf("id", "components")
        if (unread.isNotEmpty()) {
            return Result.failure(ExtractionFailure.JsonFailure.UnsupportedType(unread.sorted().joinToString(), "output", json, filename))
        }

        val fromBase = inputBase.getOrThrow().content
        val toBase = outputBase.getOrThrow().content
        for ((key, base) in listOf("input.item" to fromBase, "output.id" to toBase)) {
            if (base !in ItemVariant.POTION_BASES || base == ItemVariant.TIPPED_ARROW) {
                return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(base, key, json, filename))
            }
        }

        val bottles = ResourceQuantity.ItemQuantity(BOTTLES_PER_BREW)
        return Result.success(
            ResourceSource(
                type = ResourceSource.SourceType.RecipeTypes.BREWING,
                filename = filename,
                requiredItems = listOf(
                    MinecraftIdFactory.minecraftIdFromId(ItemVariant.potion(fromBase, inputPotion.getOrThrow())) to bottles,
                    MinecraftIdFactory.minecraftIdFromId(reagent.getOrThrow()) to ResourceQuantity.ItemQuantity(1),
                ),
                producedItems = listOf(
                    MinecraftIdFactory.minecraftIdFromId(ItemVariant.potion(toBase, outputPotion.getOrThrow())) to bottles,
                ),
            )
        )
    }

    /** One plain id. A list, or a `#tag`, would be several potions, and no recipe has one yet. */
    private fun singleId(element: JsonElement, key: String, filename: String): Result<ExtractionFailure, String> {
        val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (value == null || value.startsWith("#")) {
            Result.failure(ExtractionFailure.JsonFailure.UnsupportedType(element.toString(), key, element, filename))
        } else {
            Result.success(value)
        }
    }
}
