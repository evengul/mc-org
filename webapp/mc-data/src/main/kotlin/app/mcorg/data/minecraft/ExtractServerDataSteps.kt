package app.mcorg.data.minecraft

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.data.minecraft.extract.DataGeneratorReports
import app.mcorg.data.minecraft.extract.ExtractItemsStep
import app.mcorg.data.minecraft.extract.ItemFactsLoader
import app.mcorg.data.minecraft.extract.ItemVariantRegistry
import app.mcorg.data.minecraft.extract.ExtractResourceSources
import app.mcorg.data.minecraft.extract.ExtractionContextFactory
import app.mcorg.data.minecraft.failure.ExtractionFailure
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path

data object ExtractMinecraftDataStep : Step<Pair<MinecraftVersion.Release, Path>, ExtractionFailure, ServerData> {
    override suspend fun process(input: Pair<MinecraftVersion.Release, Path>): Result<ExtractionFailure, ServerData> {
        try {
            val contextResult = ExtractionContextFactory.create(input.first, input.second)
            if (contextResult is Result.Failure) {
                return contextResult
            }
            val context = contextResult.getOrThrow()

            // Required, unlike the context: ingestion always runs the data generator first, and a
            // version without its item facts must fail rather than store items with no stack size.
            val itemFacts = ItemFactsLoader.load(input.first, DataGeneratorReports.reportsDir(input.second))
            if (itemFacts is Result.Failure) {
                return itemFacts
            }

            val potionRegistry = ItemFactsLoader.loadPotionRegistry(input.first, DataGeneratorReports.reportsDir(input.second))
                .flatMap { ItemVariantRegistry.checkPotions(input.first, context.variants, it) }
            if (potionRegistry is Result.Failure) {
                return potionRegistry
            }

            val items = ExtractItemsStep.process(context)
            val itemSources = ExtractResourceSources.process(context)

            if (items is Result.Failure) {
                return items
            }

            if (itemSources is Result.Failure) {
                return itemSources
            }

            val allItems = (items.getOrThrow() + itemSources.getOrThrow().flatMap {
                source -> source.requiredItems.map { it.first } + source.producedItems.map { it.first }
            }).distinctBy { it.id }

            return Result.success(
                ServerData(
                    version = input.first,
                    items = allItems,
                    sources = itemSources.getOrThrow(),
                    itemFacts = itemFacts.getOrThrow(),
                )
            )
        } finally {
            DeleteFileStep.process(input.second)
        }
    }
}

data object DeleteFileStep : Step<Path, ExtractionFailure, Unit> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    override suspend fun process(input: Path): Result<ExtractionFailure, Unit> {
        return try {
            logger.info("Deleting temporary directory: {}", input)
            deleteWithRetry(input)
            Result.success()
        } catch (e: Exception) {
            logger.error("Failed to delete temporary directory: {}", input, e)
            Result.failure(ExtractionFailure.ServerFileDeletionFailed)
        }
    }

    private fun deleteWithRetry(input: Path, attempts: Int = 3) {
        repeat(attempts) { attempt ->
            if (input.toFile().deleteRecursively()) return
            if (attempt < attempts - 1) Thread.sleep(100) // Brief delay for file locks to release
        }
        throw IOException("Could not delete $input after $attempts attempts")
    }
}
