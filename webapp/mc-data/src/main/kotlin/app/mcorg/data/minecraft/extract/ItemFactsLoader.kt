package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.ItemFacts
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

/**
 * Reads which ids are items, and each item's stack size, from the data generator's reports
 * (MCO-706). Fails the version rather than guess: a registry item with no stack size is never
 * stored as 64.
 *
 * Where the stack size lives depends on the version, and the version decides which layout is
 * read, so a layout that moves fails loudly instead of being skipped:
 *
 * | versions        | source                                                                |
 * |-----------------|-----------------------------------------------------------------------|
 * | 1.18 – 1.20.4   | the committed table `stack-sizes/1.18-1.20.4.tsv` (no item components) |
 * | 1.20.5 – 1.20.6 | `reports/items.json`, `components` a list of `{type, value}`          |
 * | 1.21 – 1.21.x   | `reports/items.json`, `components` an object                          |
 * | 26.1 and later  | `reports/minecraft/components/item/<id>.json`, one file per item      |
 *
 * The item registry comes from `reports/registries.json` in every version.
 */
object ItemFactsLoader {
    private val logger = LoggerFactory.getLogger(javaClass)

    private const val STACK_SIZE = "minecraft:max_stack_size"
    private const val TABLE_RESOURCE = "/stack-sizes/1.18-1.20.4.tsv"

    /** The first version whose generator writes item components. */
    val FIRST_GENERATED = MinecraftVersion.release(20, 5)

    /** The first version that writes one component file per item instead of `items.json`. */
    val FIRST_PER_ITEM_FILES = MinecraftVersion.Release(major = 26, minor = 1, patch = 0)

    /** The fixed table for versions before [FIRST_GENERATED], read once. */
    val fixedTable: Map<String, Int> by lazy { parseTable(readTableResource()) }

    suspend fun load(version: MinecraftVersion.Release, reportsDir: Path): Result<ExtractionFailure, ItemFacts> =
        withContext(Dispatchers.IO) {
            try {
                val registries = reportsDir.resolve("registries.json")
                if (!registries.exists()) {
                    return@withContext Result.failure(ExtractionFailure.MissingFile("registries.json", version))
                }
                val itemIds = parseItemRegistry(Json.parseToJsonElement(registries.readText()))
                if (itemIds.isEmpty()) {
                    return@withContext Result.failure(ExtractionFailure.MissingContent("registries.json"))
                }

                val stackSizes = when {
                    version < FIRST_GENERATED -> fixedTable
                    version < FIRST_PER_ITEM_FILES -> {
                        val itemsJson = reportsDir.resolve("items.json")
                        if (!itemsJson.exists()) {
                            return@withContext Result.failure(ExtractionFailure.MissingFile("items.json", version))
                        }
                        parseItemsReport(Json.parseToJsonElement(itemsJson.readText()))
                    }
                    else -> {
                        val dir = reportsDir.resolve("minecraft/components/item")
                        if (!dir.isDirectory()) {
                            return@withContext Result.failure(ExtractionFailure.MissingFile("minecraft/components/item/", version))
                        }
                        dir.listDirectoryEntries("*.json").mapNotNull { file ->
                            stackSizeOf(Json.parseToJsonElement(file.readText()).jsonObject["components"])
                                ?.let { "minecraft:${file.nameWithoutExtension}" to it }
                        }.toMap()
                    }
                }

                facts(version, itemIds, stackSizes)
            } catch (e: Exception) {
                logger.error("Could not read the data generator's item reports for {}", version, e)
                Result.failure(ExtractionFailure.ItemExtractionFailed(version))
            }
        }

    /** Keeps exactly the registry's items, and fails if any of them has no stack size. */
    internal fun facts(
        version: MinecraftVersion.Release,
        itemIds: Set<String>,
        stackSizes: Map<String, Int>,
    ): Result<ExtractionFailure, ItemFacts> {
        val missing = itemIds.filter { it !in stackSizes }.sorted()
        if (missing.isNotEmpty()) {
            logger.error("{} item(s) in the {} registry have no stack size: {}", missing.size, version, missing.joinToString())
            return Result.failure(ExtractionFailure.MissingStackSize(version, missing))
        }
        logger.info("Item facts for {}: {} items in the registry, all with a stack size.", version, itemIds.size)
        return Result.success(ItemFacts(itemIds, stackSizes.filterKeys { it in itemIds }))
    }

    /**
     * The `minecraft:potion` registry without namespace, for checking the lang-derived variant list
     * against (MCO-444). Read separately from [load] so item facts stay what they were.
     */
    suspend fun loadPotionRegistry(version: MinecraftVersion.Release, reportsDir: Path): Result<ExtractionFailure, Set<String>> =
        withContext(Dispatchers.IO) {
            try {
                val registries = reportsDir.resolve("registries.json")
                if (!registries.exists()) {
                    return@withContext Result.failure(ExtractionFailure.MissingFile("registries.json", version))
                }
                Result.success(parsePotionRegistry(Json.parseToJsonElement(registries.readText())))
            } catch (e: Exception) {
                logger.error("Could not read the potion registry for {}", version, e)
                Result.failure(ExtractionFailure.ItemExtractionFailed(version))
            }
        }

    internal fun parsePotionRegistry(registries: JsonElement): Set<String> =
        (registries.jsonObject["minecraft:potion"]?.jsonObject?.get("entries")?.jsonObject?.keys
            ?: throw IllegalArgumentException("registries.json has no minecraft:potion entries"))
            .map { it.removePrefix("minecraft:") }
            .toSet()

    internal fun parseItemRegistry(registries: JsonElement): Set<String> =
        registries.jsonObject["minecraft:item"]?.jsonObject?.get("entries")?.jsonObject?.keys
            ?: throw IllegalArgumentException("registries.json has no minecraft:item entries")

    /** `items.json`: `{ "<id>": { "components": <list or object> } }`. */
    internal fun parseItemsReport(items: JsonElement): Map<String, Int> =
        items.jsonObject.mapNotNull { (id, entry) ->
            stackSizeOf(entry.jsonObject["components"])?.let { id to it }
        }.toMap()

    /**
     * The stack size in one item's components, in either spelling: 1.20.5's list of
     * `{type, value}`, or the object keyed by component type that replaced it in 1.21. Null when
     * the item has none, which [facts] then refuses.
     */
    internal fun stackSizeOf(components: JsonElement?): Int? = when (components) {
        is JsonObject -> components[STACK_SIZE]?.jsonPrimitive?.intOrNull
        is JsonArray -> components
            .map { it.jsonObject }
            .firstOrNull { it["type"]?.jsonPrimitive?.content == STACK_SIZE }
            ?.get("value")?.jsonPrimitive?.intOrNull
        else -> null
    }?.also { require(it in 1..99) { "max_stack_size $it is outside 1..99" } }

    internal fun parseTable(text: String): Map<String, Int> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val (id, size) = line.split('\t').also { require(it.size == 2) { "bad stack-size table line: $line" } }
                id to size.toInt()
            }

    private fun readTableResource(): String =
        ItemFactsLoader::class.java.getResourceAsStream(TABLE_RESOURCE)?.bufferedReader()?.use { it.readText() }
            ?: throw IllegalStateException("$TABLE_RESOURCE is not on the classpath")
}
