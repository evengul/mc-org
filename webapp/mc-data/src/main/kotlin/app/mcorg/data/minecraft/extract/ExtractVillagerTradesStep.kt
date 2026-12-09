package app.mcorg.data.minecraft.extract

import kotlin.math.floor
import app.mcorg.data.minecraft.ServerPathResolvers
import app.mcorg.data.minecraft.extract.recipe.MinecraftIdFactory
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.domain.model.minecraft.MinecraftId
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.Result
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Extracts villager trades from `data/minecraft/villager_trade/<profession>/<level>/<name>.json`.
 *
 * Introduced in Minecraft 26.1. Versions prior to 26.1 had trade data hard-coded in
 * `VillagerTrades.class` and returned nothing from the data-driven path, so this step simply
 * returns an empty list for them (directory absent).
 *
 * Each trade JSON is mapped to a single `ResourceSource`:
 * - `wants` and optional `additional_wants` become `requiredItems`
 * - `gives` becomes the single `producedItems` entry
 * - `given_item_modifiers` decide which variant `gives` is ([VariantModifiers]): a wandering
 *   trader's long invisibility potion, a librarian's random enchanted book (MCO-444). This used to
 *   say they were ignored because the tool tracks resource flow, not enchantments; a design that
 *   uses Splash Potions of Oozing made that a wrong answer. A random roll spreads the trade's
 *   count over the variants as an expected yield.
 * - A `wants` stack's `minecraft:potion_contents` component names the variant it wants (the
 *   wandering trader buys water bottles).
 * - A `count` of `0` signals runtime-calculated price and is stored as
 *   [ResourceQuantity.RuntimeCalculation]
 *
 * The first path segment (profession directory name) determines which
 * [ResourceSource.SourceType.TradeTypes] value is used.
 */
data object ExtractVillagerTradesStep : Step<ExtractionContext, ExtractionFailure, List<ResourceSource>> {
    private val logger = LoggerFactory.getLogger(javaClass)

    private val FIRST_DATA_DRIVEN_TRADES = MinecraftVersion.Release(26, 1, 0)

    private val professionToType: Map<String, ResourceSource.SourceType> = mapOf(
        "armorer" to ResourceSource.SourceType.TradeTypes.ARMORER,
        "butcher" to ResourceSource.SourceType.TradeTypes.BUTCHER,
        "cartographer" to ResourceSource.SourceType.TradeTypes.CARTOGRAPHER,
        "cleric" to ResourceSource.SourceType.TradeTypes.CLERIC,
        "farmer" to ResourceSource.SourceType.TradeTypes.FARMER,
        "fisherman" to ResourceSource.SourceType.TradeTypes.FISHERMAN,
        "fletcher" to ResourceSource.SourceType.TradeTypes.FLETCHER,
        "leatherworker" to ResourceSource.SourceType.TradeTypes.LEATHERWORKER,
        "librarian" to ResourceSource.SourceType.TradeTypes.LIBRARIAN,
        "mason" to ResourceSource.SourceType.TradeTypes.MASON,
        "shepherd" to ResourceSource.SourceType.TradeTypes.SHEPHERD,
        "smith" to ResourceSource.SourceType.TradeTypes.SMITH,
        "toolsmith" to ResourceSource.SourceType.TradeTypes.TOOLSMITH,
        "weaponsmith" to ResourceSource.SourceType.TradeTypes.WEAPONSMITH,
        "wandering_trader" to ResourceSource.SourceType.TradeTypes.WANDERING_TRADER,
    )

    override suspend fun process(input: ExtractionContext): Result<ExtractionFailure, List<ResourceSource>> {
        val tradesPath = ServerPathResolvers.resolveVillagerTradesPath(input.root)

        // Versions prior to 26.1 simply don't ship this directory — return an empty list. From
        // 26.1 on a missing folder is a rename, and parseJsonFilesRecursively fails on it.
        if (input.version < FIRST_DATA_DRIVEN_TRADES && !Files.exists(tradesPath)) {
            logger.debug("No villager_trade directory for version ${input.version} at $tradesPath — skipping trades")
            return Result.success(emptyList())
        }

        return parseJsonFilesRecursively(input.version, tradesPath) { content, filename ->
            parseFile(content, filename, input)
        }
            .map { sources ->
                sources.map { it.withNames(input) }
                    .filter { it.producedItems.isNotEmpty() }
            }
    }

    internal suspend fun parseFile(
        content: String,
        filename: String,
        context: ExtractionContext? = null,
    ): Result<ExtractionFailure, ResourceSource> {
        if (content.isEmpty()) {
            logger.warn("Empty villager trade file: $filename")
            return Result.failure(ExtractionFailure.MissingContent(filename))
        }

        val json = try {
            Json.parseToJsonElement(content)
        } catch (e: Exception) {
            logger.error("Error parsing JSON from villager trade file $filename", e)
            return Result.failure(ExtractionFailure.JsonFailure.ParseError(content, filename))
        }

        val profession = filename.substringBefore('/')
        val type = professionToType[profession]
        if (type == null) {
            logger.warn("Unknown villager trade profession: $profession in file $filename")
            return Result.failure(
                ExtractionFailure.JsonFailure.UnknownValue(profession, "profession", json, filename)
            )
        }

        val obj = when (val objResult = json.objectResult(filename)) {
            is Result.Success -> objResult.value
            is Result.Failure -> return Result.failure(objResult.error)
        }

        val wants = when (val w = parseItemStack(obj, "wants", filename, context)) {
            is Result.Success -> w.value
            is Result.Failure -> return Result.failure(w.error)
        }

        // Absent is fine; present but unreadable fails the file. `.getOrNull()` used to treat the
        // two alike, storing a two-item trade as costing one item (MCO-648).
        val additionalWants = if (obj["additional_wants"] == null) null else {
            when (val a = parseItemStack(obj, "additional_wants", filename, context)) {
                is Result.Success -> a.value
                is Result.Failure -> return Result.failure(a.error)
            }
        }

        val gives = when (val g = parseItemStack(obj, "gives", filename)) {
            is Result.Success -> g.value
            is Result.Failure -> return Result.failure(g.error)
        }

        val produced = when (val p = givenVariants(gives, obj, filename, context)) {
            is Result.Success -> p.value
            is Result.Failure -> return Result.failure(p.error)
        }

        val requiredItems = buildList {
            add(wants)
            if (additionalWants != null) add(additionalWants)
        }

        return Result.success(
            ResourceSource(
                type = type,
                filename = filename,
                requiredItems = requiredItems,
                producedItems = produced
            )
        )
    }

    /**
     * Parses a `wants` / `additional_wants` / `gives` entry of the form
     * `{ "id": "minecraft:xxx", "count": N }`.
     *
     * - Missing `count` → default to 1.
     * - `count == 0` → [ResourceQuantity.RuntimeCalculation] (signals the real price is computed
     *   at runtime, e.g. librarian enchanted-book trades).
     */
    /**
     * What `gives` becomes after `given_item_modifiers`. One variant keeps the trade's count; a
     * random roll gives each variant its expected share of it.
     */
    private fun givenVariants(
        gives: Pair<MinecraftId, ResourceQuantity>,
        obj: JsonObject,
        filename: String,
        context: ExtractionContext?,
    ): Result<ExtractionFailure, List<Pair<MinecraftId, ResourceQuantity>>> {
        val (item, quantity) = gives
        // 26.3 renamed the list `given_item_modifiers` to `given_item_modifier` (a list, or one
        // object inline), the same rename as loot's `functions` -> `modifier`. Reading only the old
        // key would silently give every 26.3 potion trade the bare base item.
        val modifiers = VariantModifiers.modifiersOf(obj, "given_item_modifiers") +
            VariantModifiers.modifiersOf(obj, "given_item_modifier")
        if (context == null || !VariantModifiers.mayChange(item.id, modifiers)) return Result.success(listOf(gives))
        return VariantModifiers.resolve(item.id, modifiers, context, filename).mapSuccess { variants ->
            variants.map { (id, share) ->
                val variantQuantity = when {
                    share == 1.0 -> quantity
                    quantity is ResourceQuantity.ItemQuantity -> ResourceQuantity.ExpectedYield(quantity.itemQuantity * share)
                    else -> quantity
                }
                MinecraftIdFactory.minecraftIdFromId(id) to variantQuantity
            }
        }
    }

    /**
     * The variant a wanted stack names through `components`, or [id] itself. Only
     * `minecraft:potion_contents` decides a variant a trade can ask for.
     */
    private fun wantedVariant(id: String, stack: JsonObject, context: ExtractionContext?): String {
        if (context == null || id !in ItemVariant.POTION_BASES) return id
        val contents = (stack["components"] as? JsonObject)?.get("minecraft:potion_contents") ?: return id
        val potion = when (contents) {
            is JsonPrimitive -> contents.content
            is JsonObject -> (contents["potion"] as? JsonPrimitive)?.content
            else -> null
        } ?: return id
        return context.variants.potionVariant(id, potion) ?: id
    }

    private suspend fun parseItemStack(
        obj: JsonObject,
        key: String,
        filename: String,
        context: ExtractionContext? = null,
    ): Result<ExtractionFailure, Pair<MinecraftId, ResourceQuantity>> {
        val element = obj[key] ?: return Result.failure(
            ExtractionFailure.JsonFailure.KeyNotFound(obj, key, filename)
        )
        val stack = when (val r = element.objectResult(filename)) {
            is Result.Success -> r.value
            is Result.Failure -> return Result.failure(r.error)
        }

        val idResult = stack.getResult("id", filename)
            .flatMap { it.primitiveResult(filename).mapSuccess { p -> p.content } }
        val id = when (idResult) {
            is Result.Success -> idResult.value
            is Result.Failure -> return Result.failure(idResult.error)
        }

        val quantity = when (val q = parseQuantity(stack, filename)) {
            is Result.Success -> q.value
            is Result.Failure -> return Result.failure(q.error)
        }

        return Result.success(MinecraftIdFactory.minecraftIdFromId(wantedVariant(id, stack, context)) to quantity)
    }

    /**
     * A missing `count` is 1, and 0 is a runtime-calculated price. Anything else that is not a
     * non-negative number fails the file: it used to become 1, pricing the trade at one item
     * whatever the file said (MCO-648).
     */
    private fun parseQuantity(stack: JsonObject, filename: String): Result<ExtractionFailure, ResourceQuantity> {
        val countElement = stack["count"] ?: return Result.success(ResourceQuantity.ItemQuantity(1))
        val primitive = when (val p = countElement.primitiveResult(filename)) {
            is Result.Success -> p.value
            is Result.Failure -> {
                logger.warn("Villager trade count is not a number in $filename: $countElement")
                return Result.failure(p.error)
            }
        }
        // counts are stored as floats in the JSON (e.g. "count": 20.0); accept either form, but
        // only a whole number: 0.5 would truncate to 0 and read as a runtime price.
        val intValue = primitive.content.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it == floor(it) && it <= Int.MAX_VALUE }
            ?.toInt()

        return when {
            intValue == null || intValue < 0 -> {
                logger.warn("Villager trade count '${primitive.content}' is not a non-negative whole number in $filename")
                Result.failure(ExtractionFailure.JsonFailure.UnknownValue(primitive.content, "count", stack, filename))
            }
            intValue == 0 -> Result.success(ResourceQuantity.RuntimeCalculation)
            else -> Result.success(ResourceQuantity.ItemQuantity(intValue))
        }
    }

}
