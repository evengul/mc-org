package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.ServerPathResolvers
import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.pipeline.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Axe-stripping, hoe-tilling and shovel-flattening, read from the jar's
 * `data/minecraft/block_transformer/` folder (MCO-711).
 *
 * 26.3 made `minecraft:block_transformer` a datapack registry: an item names a transformer by id
 * (`"minecraft:block_transformer": "minecraft:axe"`), and the transformer's rules are JSON. Before
 * 26.3 the same interactions are game code, and [SyntheticSources] hardcodes them; from 26.3 it
 * leaves them to this. Each rule becomes one [SourceType.MechanicTypes.IN_WORLD_TRANSFORM]: one
 * input block, one output block, plus the transformer's `loot` table when it names one.
 *
 * ## Which transformers
 *
 * Only [CARRIERS], the ones an item carries. 26.4 adds `honeycomb.json` (waxing) that no item
 * carries yet — the patch notes say "currently only from dispensers" — and reading the whole
 * folder would put waxing next to `axe.json`'s `wax_off`, a `copper ↔ waxed_copper` cycle.
 *
 * ## Which rules
 *
 * Entries whose `particle` is in [DEFERRED_PARTICLES] are skipped: scraping oxidation off copper,
 * and taking wax off. Neither had a source before, and whether the copper family should is
 * MCO-314's decision — scraping alone does not make `oxidized_copper` obtainable, it only adds
 * edges away from it. Remove the particle from the set when MCO-314 decides.
 *
 * ## Shape (26.3, 26.4-rc-1)
 *
 * A file is a list of entries; an entry's `block_state_provider` is `minecraft:rule_based`, a
 * first-match list of `{if_true, then}`.
 *  - `if_true` is `matching_blocks` (`blocks`: an id, `#tag` or list), `matching_block_tag`
 *    (`tag`), or `all_of` over those. A predicate with an `offset` tests a *neighbour* — "air
 *    above", for farmland and paths — so it is a condition, not an input.
 *  - `then` is a block state `{id, properties}` or `copy_properties` with `source.id`.
 *
 * A rule with no un-offset block predicate has nothing to consume, so it is skipped and logged.
 * Everything else unknown — a provider, predicate or `then` type — fails the version, like every
 * other parser here: a format that moves should be loud.
 *
 * A tag input expands to one source per member, so the planner compares "hoe the dirt" with "hoe
 * the grass block" like any other two sources.
 */
object BlockTransformers {
    private val logger = LoggerFactory.getLogger(javaClass)

    /** The first version whose block transformers are data. 26.2 has no `block_transformer/` folder. */
    val FIRST_VERSION = MinecraftVersion.Release(major = 26, minor = 3, patch = 0)

    /** The transformers an item names. Each must be present from [FIRST_VERSION] on. */
    val CARRIERS = listOf("axe", "hoe", "shovel")

    /** Scrape and wax-off — left to MCO-314; see the class comment. */
    val DEFERRED_PARTICLES = setOf("scrape", "wax_off")

    private const val DIRECTORY = "block_transformer"

    /** One rule, resolved to a single input block. */
    internal data class Transform(
        val carrier: String,
        val input: String,
        val output: String,
        /** The loot table's id, `minecraft:till/rooted_dirt`, when the entry names one. */
        val loot: String?,
    )

    /**
     * Every transform in [CARRIERS]' files, or an empty list before [FIRST_VERSION].
     * [blockTag] resolves a block tag id (no `#`) to its member block ids.
     */
    internal suspend fun read(
        version: MinecraftVersion.Release,
        root: Path,
        blockTag: (String) -> List<String> = { blockTagMembers(version, root, it) },
    ): Result<ExtractionFailure, List<Transform>> = withContext(Dispatchers.IO) {
        if (version < FIRST_VERSION) return@withContext Result.success(emptyList())

        val transforms = mutableListOf<Transform>()
        for (carrier in CARRIERS) {
            val file = root.resolve(DIRECTORY).resolve("$carrier.json")
            if (!file.exists()) {
                return@withContext Result.failure(ExtractionFailure.MissingFile("$DIRECTORY/$carrier.json", version))
            }
            // A tag read failing (missing or malformed block tag) throws from inside [parse].
            val parsed = try {
                parse(carrier, Json.parseToJsonElement(file.readText()), blockTag)
            } catch (e: Exception) {
                logger.error("Could not read {}/{}.json for {}", DIRECTORY, carrier, version, e)
                return@withContext Result.failure(ExtractionFailure.JsonFailure.ParseError("", "$DIRECTORY/$carrier.json"))
            }
            when (parsed) {
                is Result.Failure -> return@withContext parsed
                is Result.Success -> transforms += parsed.value
            }
        }
        Result.success(transforms)
    }

    /** One transformer file. First match wins in game, so a block named twice keeps its first rule. */
    internal fun parse(
        carrier: String,
        json: JsonElement,
        blockTag: (String) -> List<String>,
    ): Result<ExtractionFailure, List<Transform>> {
        val filename = "$DIRECTORY/$carrier.json"
        val entries = json as? JsonArray ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnArray(json, filename))

        val transforms = linkedMapOf<String, Transform>()
        var skipped = 0
        for (entry in entries) {
            val entryObject = entry as? JsonObject
                ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(entry, filename))
            if (entryObject.string("particle") in DEFERRED_PARTICLES) continue

            val provider = entryObject["block_state_provider"] as? JsonObject
                ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(entryObject, "block_state_provider", filename))
            val providerType = provider.string("type")
            if (providerType != "minecraft:rule_based") {
                return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(providerType ?: "", "type", provider, filename))
            }
            val rules = provider["rules"] as? JsonArray
                ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(provider, "rules", filename))
            val loot = entryObject.string("loot")

            for (rule in rules) {
                val ruleObject = rule as? JsonObject
                    ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(rule, filename))
                val inputs = when (val r = inputsOf(ruleObject["if_true"], filename, blockTag)) {
                    is Result.Failure -> return r
                    is Result.Success -> r.value
                }
                val output = when (val r = outputOf(ruleObject["then"], filename)) {
                    is Result.Failure -> return r
                    is Result.Success -> r.value
                }
                if (inputs == null) {
                    skipped++
                    continue
                }
                inputs.forEach { input -> transforms.putIfAbsent(input, Transform(carrier, input, output, loot)) }
            }
        }
        if (skipped > 0) logger.warn("{}: skipped {} rule(s) with no input block", filename, skipped)
        return Result.success(transforms.values.toList())
    }

    /**
     * The blocks a rule consumes, or null when it tests only neighbours. More than one un-offset
     * block predicate would be an input we cannot express as one block, so it fails.
     */
    private fun inputsOf(
        predicate: JsonElement?,
        filename: String,
        blockTag: (String) -> List<String>,
    ): Result<ExtractionFailure, List<String>?> {
        val obj = predicate as? JsonObject
            ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(predicate ?: JsonPrimitive(""), "if_true", filename))
        val leaves = when (obj.string("type")) {
            "minecraft:all_of" -> (obj["predicates"] as? JsonArray)?.map { it as? JsonObject }
                ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, "predicates", filename))
            else -> listOf(obj)
        }
        val inputs = mutableListOf<List<String>>()
        for (leaf in leaves) {
            if (leaf == null) return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(obj, filename))
            val type = leaf.string("type")
            if (type != "minecraft:matching_blocks" && type != "minecraft:matching_block_tag") {
                return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(type ?: "", "type", leaf, filename))
            }
            // A neighbour test ("air above") is a condition, never resolved as an input.
            if ("offset" in leaf) continue
            inputs += if (type == "minecraft:matching_blocks") {
                blocksOf(leaf["blocks"], blockTag)
                    ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(leaf, "blocks", filename))
            } else {
                blockTag(leaf.string("tag") ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(leaf, "tag", filename)))
            }
        }
        return when (inputs.size) {
            0 -> Result.success(null)
            1 -> Result.success(inputs.single())
            else -> Result.failure(ExtractionFailure.JsonFailure.UnsupportedType("all_of", "predicates", obj, filename))
        }
    }

    /** `blocks`: one id, a `#tag`, or a list of ids. */
    private fun blocksOf(blocks: JsonElement?, blockTag: (String) -> List<String>): List<String>? = when (blocks) {
        is JsonPrimitive -> blocks.contentOrNull?.let { if (it.startsWith("#")) blockTag(it.removePrefix("#")) else listOf(it) }
        is JsonArray -> blocks.map { it.jsonPrimitive.content }
        else -> null
    }

    private fun outputOf(then: JsonElement?, filename: String): Result<ExtractionFailure, String> {
        val obj = then as? JsonObject
            ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(then ?: JsonPrimitive(""), "then", filename))
        val id = when (val type = obj.string("type")) {
            null -> obj.string("id")
            "minecraft:copy_properties" -> (obj["source"] as? JsonObject)?.string("id")
            else -> return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(type, "type", obj, filename))
        }
        return id?.let { Result.success(it) }
            ?: Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, "id", filename))
    }

    /**
     * The transforms as sources, folding each named loot table into its transform.
     *
     * A folded table is removed from [lootTables]: `till/rooted_dirt.json` alone says "hanging
     * roots, for nothing", where the truth is "hanging roots, by hoeing rooted dirt". Returns the
     * new sources and the loot sources that remain. A loot table named but not extracted fails.
     * Sources naming an id outside [itemIds] are dropped, the same filter [SyntheticSources] uses.
     */
    internal fun toSources(
        version: MinecraftVersion.Release,
        transforms: List<Transform>,
        lootTables: List<ResourceSource>,
        itemIds: Set<String>,
    ): Result<ExtractionFailure, Pair<List<ResourceSource>, List<ResourceSource>>> {
        val lootByFilename = lootTables.associateBy { it.filename }
        val folded = mutableSetOf<String>()

        val sources = transforms.map { t ->
            val drops = t.loot?.let { id ->
                val lootFile = id.substringAfter(':') + ".json"
                val table = lootByFilename[lootFile]
                    ?: return Result.failure(ExtractionFailure.MissingFile("loot_table/$lootFile", version))
                folded += lootFile
                table.producedItems
            }.orEmpty()

            ResourceSource(
                type = SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                filename = "$DIRECTORY/${t.carrier}/${t.input.substringAfter(':')}.json",
                requiredItems = listOf(Item(t.input, "") to ResourceQuantity.ItemQuantity(1)),
                producedItems = listOf(Item(t.output, "") to ResourceQuantity.ItemQuantity(1)) + drops,
            )
        }.filter { source ->
            (source.producedItems + source.requiredItems).all { (id, _) -> id.id in itemIds }
        }

        return Result.success(sources to lootTables.filterNot { it.filename in folded })
    }

    /** A block tag's members, read from `tags/block/`, nested tags expanded and cycles cut. */
    internal fun blockTagMembers(version: MinecraftVersion.Release, root: Path, tag: String): List<String> {
        val dir = ServerPathResolvers.resolveBlockTagsPath(root, version)
        fun expand(tag: String, resolving: MutableSet<String>): List<String> {
            if (!resolving.add(tag)) return emptyList()
            val file = dir.resolve(tag.substringAfter(':') + ".json")
            require(file.exists()) { "block tag $tag is not in ${dir.fileName}/" }
            val values = (Json.parseToJsonElement(file.readText()) as JsonObject)["values"] as JsonArray
            return values.flatMap { value ->
                val id = when (value) {
                    is JsonPrimitive -> value.content
                    is JsonObject -> value.string("id") ?: error("tag entry without id in $tag")
                    else -> error("unreadable tag entry in $tag")
                }
                if (id.startsWith("#")) expand(id.removePrefix("#"), resolving) else listOf(id)
            }.also { resolving.remove(tag) }
        }
        return expand(tag, mutableSetOf()).distinct()
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
