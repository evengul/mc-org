package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.data.minecraft.extract.loot.ExtractLootTables
import app.mcorg.data.minecraft.extract.recipe.ExtractRecipesStep

data object ExtractResourceSources : Step<ExtractionContext, ExtractionFailure, List<ResourceSource>> {
    override suspend fun process(input: ExtractionContext): Result<ExtractionFailure, List<ResourceSource>> {
        val lootTablesResult = ExtractLootTables.process(input)
        val recipesResult = ExtractRecipesStep.process(input)
        val tradesResult = ExtractVillagerTradesStep.process(input)

        val transformsResult = BlockTransformers.read(input.version, input.root)

        return lootTablesResult.flatMap { allLootTables ->
            transformsResult.flatMap { transforms ->
                BlockTransformers.toSources(input.version, transforms, allLootTables, input.itemIds)
            }.flatMap { (transformSources, lootTables) ->
                recipesResult.flatMap { recipes ->
                    tradesResult.map { trades ->
                        lootTables + recipes + trades + transformSources.map { it.withNames(input) } +
                            SyntheticSources.all(input.itemIds, input.version)
                    }
                }
            }
        }
    }
}
