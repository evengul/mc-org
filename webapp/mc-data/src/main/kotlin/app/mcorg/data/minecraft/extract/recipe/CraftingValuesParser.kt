package app.mcorg.data.minecraft.extract.recipe

import app.mcorg.pipeline.Result
import app.mcorg.data.minecraft.extract.arrayResult
import app.mcorg.data.minecraft.extract.getResult
import app.mcorg.data.minecraft.extract.objectResult
import app.mcorg.data.minecraft.failure.ExtractionFailure
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory

object CraftingValuesParser {
    private val logger = LoggerFactory.getLogger(CraftingValuesParser::class.java)

    suspend fun parse(
        json: JsonElement,
        filename: String
    ) : Result<ExtractionFailure, Pair<String, List<List<String>>>> {
        val resultIdResult = RecipeItemIdParser.parse(json, filename)

        // Every ingredient, and every alternative inside one, must be readable. Dropping one
        // stores the recipe as needing less than it does, and no test notices (MCO-648).
        val ingredientListResult = json.objectResult(filename).flatMap { it.getResult("ingredients", filename) }
            .flatMap { it.arrayResult(filename) }
            .flatMap { ingredients -> parseIngredients(ingredients, filename) }

        if (resultIdResult is Result.Failure || ingredientListResult is Result.Failure) {
            logger.warn("Crafting recipe missing ingredients or result id in $filename")
            return Result.failure(
                ExtractionFailure.Multiple(
                    buildList {
                        if (resultIdResult is Result.Failure) add(resultIdResult.error)
                        if (ingredientListResult is Result.Failure) add(ingredientListResult.error)
                    }
                )
            )
        }

        return Result.success(
            resultIdResult.getOrThrow() to ingredientListResult.getOrThrow()
        )
    }

    private fun parseIngredients(
        ingredients: JsonArray,
        filename: String,
    ): Result<ExtractionFailure, List<List<String>>> {
        val parsed = ArrayList<List<String>>(ingredients.size)
        for (value in ingredients) {
            val alternatives = if (value is JsonArray) value.toList() else listOf(value)
            val ids = alternatives.map { parseItemRef(it) }
            if (ids.isEmpty() || ids.any { it == null }) {
                logger.warn("Unreadable ingredient in recipe: $value in file $filename")
                return Result.failure(
                    ExtractionFailure.JsonFailure.UnknownValue(value.toString(), "ingredients", value, filename)
                )
            }
            parsed += ids.filterNotNull()
        }
        return Result.success(parsed)
    }
}
