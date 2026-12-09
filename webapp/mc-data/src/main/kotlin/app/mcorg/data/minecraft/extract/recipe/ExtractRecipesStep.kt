package app.mcorg.data.minecraft.extract.recipe

import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import app.mcorg.data.minecraft.ServerPathResolvers
import app.mcorg.data.minecraft.extract.ExtractionContext
import app.mcorg.data.minecraft.extract.getResult
import app.mcorg.data.minecraft.extract.objectResult
import app.mcorg.data.minecraft.extract.primitiveResult
import app.mcorg.data.minecraft.extract.parseJsonFilesRecursively
import app.mcorg.data.minecraft.extract.withNames
import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.pipeline.Step
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

data object ExtractRecipesStep : Step<ExtractionContext, ExtractionFailure, List<ResourceSource>> {
    private val logger = LoggerFactory.getLogger(javaClass)
    override suspend fun process(input: ExtractionContext): Result<ExtractionFailure, List<ResourceSource>> {
        // Built once per version, off the same tag registry withNames reads: a recipe's inline
        // alternative list is spelled as a `#mcorg:choice/…` tag by the parsers, and any such set
        // that vanilla already names becomes that vanilla tag here rather than a second name for
        // the same question (MCO-486).
        val canonicaliser = ChoiceTagCanonicaliser.from(input)
        return parseJsonFilesRecursively(input.version, ServerPathResolvers.resolveRecipesPath(input.root, input.version)) { content, filename ->
            parseFile(content, filename)
        }
            .flatMapSuccess { sources -> checkBrewingVariants(sources, input) }
            .map { sources ->
                sources.flatMap { imbueVariants(it, input) }
                    .map { canonicaliser.canonicalise(it).withNames(input) }
                    .filter { it.producedItems.isNotEmpty() }
            }
    }

    /**
     * `crafting_imbue` carries the potion over: a Lingering Potion of Poison and eight arrows make
     * eight Arrows of Poison. Written against the base ids it reads `lingering_potion -> tipped_arrow`,
     * which says nothing about which arrow, so it becomes one recipe per potion both variants exist
     * for (MCO-444). Each keeps the file's name with the potion appended, so every source node stays
     * unique. Not brewing: no potion changes into another here.
     */
    internal fun imbueVariants(source: ResourceSource, context: ExtractionContext): List<ResourceSource> {
        if (source.type != ResourceSource.SourceType.RecipeTypes.CRAFTING_IMBUE) return listOf(source)
        val potionInput = source.requiredItems.singleOrNull { (item, _) -> item.id in ItemVariant.POTION_BASES } ?: return listOf(source)
        val result = source.producedItems.singleOrNull()?.takeIf { (item, _) -> item.id in ItemVariant.POTION_BASES } ?: return listOf(source)
        if (context.variants.potions.isEmpty()) return listOf(source)

        return context.variants.potions.mapNotNull { potion ->
            val input = context.variants.potionVariant(potionInput.first.id, potion) ?: return@mapNotNull null
            val output = context.variants.potionVariant(result.first.id, potion) ?: return@mapNotNull null
            source.copy(
                filename = "${source.filename.removeSuffix(".json")}/$potion.json",
                requiredItems = source.requiredItems.map { (item, quantity) ->
                    (if (item.id == potionInput.first.id) MinecraftIdFactory.minecraftIdFromId(input) else item) to quantity
                },
                producedItems = listOf(MinecraftIdFactory.minecraftIdFromId(output) to result.second),
            )
        }
    }

    /**
     * Fails the version when a brewing recipe names a potion variant its catalog lacks. Dropping
     * the recipe instead would quietly cut a brewing chain in two, and the store would refuse the
     * id anyway: it is a foreign key into the version's items.
     */
    internal fun checkBrewingVariants(
        sources: List<ResourceSource>,
        context: ExtractionContext,
    ): Result<ExtractionFailure, List<ResourceSource>> {
        val unknown = sources.asSequence()
            .filter { it.type == ResourceSource.SourceType.RecipeTypes.BREWING }
            .flatMap { it.requiredItems + it.producedItems }
            .map { (item, _) -> item.id }
            .filter { ItemVariant.isVariant(it) && it !in context.itemIds }
            .toSortedSet()
        return if (unknown.isEmpty()) Result.success(sources)
        else Result.failure(ExtractionFailure.UnknownBrewingVariants(context.version, unknown.toList()))
    }

    private suspend fun parseFile(
        content: String,
        filename: String
    ): Result<ExtractionFailure, ResourceSource> {
        if (content.isEmpty()) {
            logger.warn("Empty recipe file: $filename")
            return Result.failure(ExtractionFailure.MissingContent(filename))
        }
        val json = try {
            Json.parseToJsonElement(content)
        } catch (e: Exception) {
            logger.error("Error parsing JSON from recipe file $content", e)
            return Result.failure(ExtractionFailure.JsonFailure.ParseError(content, filename))
        }

        return try {
            val typeResult = json.objectResult(filename).flatMap { it.getResult("type", filename) }.flatMap { it.primitiveResult(filename) }
                .mapSuccess { it.content }
            if (typeResult is Result.Failure) {
                logger.warn("Recipe file $filename missing 'type' field")
                return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(json, "type", filename))
            }
            when (val type = typeResult.getOrThrow()) {
                "minecraft:crafting_shaped" -> ShapedRecipeParser.parse(json, filename)
                "minecraft:crafting_shapeless" -> ShapelessRecipeParser.parse(json, filename)
                "minecraft:smithing_transform",
                "minecraft:smithing" -> SmithingTransformParser.parse(json, filename)
                "minecraft:crafting_transmute" -> TransmuteRecipeParser.parse(json, filename)
                "minecraft:crafting_imbue" -> CraftingImbueParser.parse(json, filename)
                "minecraft:smelting" -> SimpleRecipeParser.parse(
                    json,
                    ResourceSource.SourceType.RecipeTypes.SMELTING,
                    filename
                )

                "minecraft:blasting" -> SimpleRecipeParser.parse(
                    json,
                    ResourceSource.SourceType.RecipeTypes.BLASTING,
                    filename
                )

                "minecraft:smoking" -> SimpleRecipeParser.parse(json, ResourceSource.SourceType.RecipeTypes.SMOKING, filename)
                "minecraft:campfire_cooking" -> SimpleRecipeParser.parse(
                    json,
                    ResourceSource.SourceType.RecipeTypes.CAMPFIRE_COOKING,
                    filename
                )

                "minecraft:stonecutting" -> SimpleRecipeParser.parse(
                    json,
                    ResourceSource.SourceType.RecipeTypes.STONECUTTING,
                    filename
                )

                // Brewing (26.3+) writes a component onto an item whose id does not change, like
                // the ignored types below, but the potion it writes is a variant with an id of its
                // own (ItemVariant, MCO-444), so it reads as one variant turning into another.
                "minecraft:brewing" -> BrewingRecipeParser.parse(json, filename)

                // Ignored on purpose: each writes a *component* onto an item whose id does not
                // change, and nothing gives that component an id, so flattened to ids they are
                // all `x -> x`.
                "minecraft:smithing_trim",
                "minecraft:crafting_decorated_pot",
                "minecraft:crafting_dye" -> Result.success(
                    ResourceSource(
                        type = ResourceSource.SourceType.RecipeTypes.IGNORED,
                        filename = filename
                    )
                )

                else -> {
                    if (type.contains("_special_")) {
                        Result.success(
                            ResourceSource(
                                type = ResourceSource.SourceType.RecipeTypes.IGNORED,
                                filename = filename
                            )
                        )
                    } else {
                        logger.warn("Unknown recipe type: $type in file $filename")
                        Result.failure(ExtractionFailure.JsonFailure.UnknownValue(type, "type", json, filename))
                    }
                }
            }
        } catch (e: Exception) {
            logger.error("Error parsing recipe file $filename", e)
            Result.failure(ExtractionFailure.JsonFailure.ParseError(content, filename))
        }
    }
}
