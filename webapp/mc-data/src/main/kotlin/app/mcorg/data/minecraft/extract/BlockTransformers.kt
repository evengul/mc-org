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
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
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
 * carries yet — the patch notes say "currently only from dispensers" — and reading it would put
 * waxing next to `axe.json`'s `wax_off`, a `copper ↔ waxed_copper` cycle. It is in [IGNORED] by
 * name; any *other* file in the folder fails the version, so a new transformer is a decision,
 * not something that silently goes unread.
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
 * Everything else unknown — a file, an entry key, a provider, predicate or `then` type — fails
 * the version, like every other parser here. Entry keys are checked too because a key that is
 * merely no longer read is silent: a renamed `loot` would drop hanging roots' till source with
 * every test green (mc-data/CLAUDE.md, MCO-567).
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

    /** Transformers deliberately not read: honeycomb, which no item carries (26.4). See the class comment. */
    val IGNORED = setOf("honeycomb")

    /** Scrape and wax-off — left to MCO-314; see the class comment. */
    val DEFERRED_PARTICLES = setOf("scrape", "wax_off")

    /** Every entry key seen in 26.3 and 26.4-rc-1. Anything else fails the version. */
    private val KNOWN_ENTRY_KEYS = setOf(
        "block_state_provider", "loot", "particle", "sound", "item_damage_per_use", "disallowed_faces",
        "drop_strategy", "transform_type", "update_from_neighbors", "consume_on_use",
    )

    private const val DIRECTORY = "block_transformer"

    /** One rule, resolved to a single input block. */
    internal data class Transform(
        val carrier: String,
        val input: String,
        val output: String,
        /** The loot table's id, `minecraft:till/rooted_dirt`, when the entry names one. */
        val loot: String?,
    )

    /** Resolves a block tag id (no `#`) to its member block ids. */
    internal fun interface BlockTagResolver {
        fun members(tag: String): Result<ExtractionFailure, List<String>>
    }

    /** Every transform in [CARRIERS]' files, or an empty list before [FIRST_VERSION]. */
    internal suspend fun read(
        version: MinecraftVersion.Release,
        root: Path,
        blockTag: BlockTagResolver = BlockTagResolver { blockTagMembers(version, root, it) },
    ): Result<ExtractionFailure, List<Transform>> = withContext(Dispatchers.IO) {
        if (version < FIRST_VERSION) return@withContext Result.success(emptyList())

        val dir = root.resolve(DIRECTORY)
        if (!dir.isDirectory()) return@withContext Result.failure(ExtractionFailure.MissingFile("$DIRECTORY/", version))
        val unexpected = dir.listDirectoryEntries("*.json").map { it.nameWithoutExtension }
            .filter { it !in CARRIERS && it !in IGNORED }
            .sorted()
        if (unexpected.isNotEmpty()) {
            logger.error("{} has transformer(s) nobody decided on: {}", version, unexpected)
            return@withContext Result.failure(ExtractionFailure.UnexpectedFiles(DIRECTORY, unexpected, version))
        }

        val transforms = mutableListOf<Transform>()
        for (carrier in CARRIERS) {
            val filename = "$DIRECTORY/$carrier.json"
            val file = dir.resolve("$carrier.json")
            if (!file.exists()) return@withContext Result.failure(ExtractionFailure.MissingFile(filename, version))
            val content = file.readText()
            val json = try {
                Json.parseToJsonElement(content)
            } catch (e: SerializationException) {
                logger.error("Could not parse {} for {}", filename, version, e)
                return@withContext Result.failure(ExtractionFailure.JsonFailure.ParseError(content, filename))
            }
            when (val parsed = parse(carrier, json, blockTag)) {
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
        blockTag: BlockTagResolver,
    ): Result<ExtractionFailure, List<Transform>> {
        val filename = "$DIRECTORY/$carrier.json"
        val entries = json as? JsonArray ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnArray(json, filename))

        val transforms = linkedMapOf<String, Transform>()
        var skipped = 0
        for (entry in entries) {
            val entryObject = entry as? JsonObject
                ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(entry, filename))
            entryObject.keys.firstOrNull { it !in KNOWN_ENTRY_KEYS }?.let { key ->
                return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(key, "entry key", entryObject, filename))
            }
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
                val inputs = when (val r = inputsOf(ruleObject["if_true"], ruleObject, filename, blockTag)) {
                    is Result.Failure -> return r
                    is Result.Success -> r.value
                }
                val output = when (val r = outputOf(ruleObject["then"], ruleObject, filename)) {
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
        rule: JsonObject,
        filename: String,
        blockTag: BlockTagResolver,
    ): Result<ExtractionFailure, List<String>?> {
        val obj = predicate as? JsonObject
            ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(rule, "if_true", filename))
        val leaves: List<JsonElement> = when (obj.string("type")) {
            "minecraft:all_of" -> obj["predicates"] as? JsonArray
                ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, "predicates", filename))
            else -> listOf(obj)
        }
        val inputs = mutableListOf<List<String>>()
        for (leafElement in leaves) {
            val leaf = leafElement as? JsonObject
                ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(leafElement, filename))
            val type = leaf.string("type")
            if (type != "minecraft:matching_blocks" && type != "minecraft:matching_block_tag") {
                return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(type ?: "", "type", leaf, filename))
            }
            // A neighbour test ("air above") is a condition, never resolved as an input.
            if ("offset" in leaf) continue
            val blocks = if (type == "minecraft:matching_blocks") {
                blocksOf(leaf, filename, blockTag)
            } else {
                val tag = leaf.string("tag") ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(leaf, "tag", filename))
                blockTag.members(tag)
            }
            when (blocks) {
                is Result.Failure -> return blocks
                is Result.Success -> inputs += blocks.value
            }
        }
        return when (inputs.size) {
            0 -> Result.success(null)
            1 -> Result.success(inputs.single())
            else -> Result.failure(ExtractionFailure.JsonFailure.UnsupportedType("all_of", "predicates", obj, filename))
        }
    }

    /** `blocks`: one id, a `#tag`, or a list of ids. */
    private fun blocksOf(leaf: JsonObject, filename: String, blockTag: BlockTagResolver): Result<ExtractionFailure, List<String>> =
        when (val blocks = leaf["blocks"]) {
            is JsonPrimitive -> {
                val id = blocks.contentOrNull ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(leaf, "blocks", filename))
                if (id.startsWith("#")) blockTag.members(id.removePrefix("#")) else Result.success(listOf(id))
            }
            is JsonArray -> Result.success(
                blocks.map {
                    (it as? JsonPrimitive)?.contentOrNull
                        ?: return Result.failure(ExtractionFailure.JsonFailure.NotAPrimitive(it, filename))
                }
            )
            else -> Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(leaf, "blocks", filename))
        }

    private fun outputOf(then: JsonElement?, rule: JsonObject, filename: String): Result<ExtractionFailure, String> {
        val obj = then as? JsonObject
            ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(rule, "then", filename))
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
     * Sources naming an id outside [itemIds] are dropped, the same filter [SyntheticSources] uses —
     * and a table is only removed when a transform that kept it survived that filter.
     */
    internal fun toSources(
        version: MinecraftVersion.Release,
        transforms: List<Transform>,
        lootTables: List<ResourceSource>,
        itemIds: Set<String>,
    ): Result<ExtractionFailure, Pair<List<ResourceSource>, List<ResourceSource>>> {
        val lootByFilename = lootTables.associateBy { it.filename }

        val sources = transforms.map { t ->
            val lootFile = t.loot?.let { it.substringAfter(':') + ".json" }
            val drops = lootFile?.let {
                (lootByFilename[it] ?: return Result.failure(ExtractionFailure.MissingFile("loot_table/$it", version))).producedItems
            }.orEmpty()

            lootFile to ResourceSource(
                type = SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                filename = "$DIRECTORY/${t.carrier}/${t.input.substringAfter(':')}.json",
                requiredItems = listOf(Item(t.input, "") to ResourceQuantity.ItemQuantity(1)),
                producedItems = listOf(Item(t.output, "") to ResourceQuantity.ItemQuantity(1)) + drops,
            )
        }.filter { (_, source) ->
            (source.producedItems + source.requiredItems).all { (id, _) -> id.id in itemIds }
        }

        val folded = sources.mapNotNullTo(mutableSetOf()) { it.first }
        return Result.success(sources.map { it.second } to lootTables.filterNot { it.filename in folded })
    }

    /** A block tag's members, read from `tags/block/`, nested tags expanded and cycles cut. */
    internal fun blockTagMembers(version: MinecraftVersion.Release, root: Path, tag: String): Result<ExtractionFailure, List<String>> {
        val dir = ServerPathResolvers.resolveBlockTagsPath(root, version)

        fun expand(tag: String, resolving: MutableSet<String>): Result<ExtractionFailure, List<String>> {
            if (!resolving.add(tag)) return Result.success(emptyList())
            val relative = "tags/${dir.fileName}/${tag.substringAfter(':')}.json"
            val file = dir.resolve(tag.substringAfter(':') + ".json")
            if (!file.exists()) return Result.failure(ExtractionFailure.MissingFile(relative, version))
            val content = file.readText()
            val json = try {
                Json.parseToJsonElement(content)
            } catch (e: SerializationException) {
                logger.error("Could not parse {} for {}", relative, version, e)
                return Result.failure(ExtractionFailure.JsonFailure.ParseError(content, relative))
            }
            val values = (json as? JsonObject)?.get("values") as? JsonArray
                ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(json, "values", relative))
            val members = mutableListOf<String>()
            for (value in values) {
                val id = when (value) {
                    is JsonPrimitive -> value.contentOrNull
                    is JsonObject -> value.string("id")
                    else -> null
                } ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(value, "id", relative))
                if (id.startsWith("#")) {
                    when (val nested = expand(id.removePrefix("#"), resolving)) {
                        is Result.Failure -> return nested
                        is Result.Success -> members += nested.value
                    }
                } else {
                    members += id
                }
            }
            resolving.remove(tag)
            return Result.success(members)
        }

        return expand(tag, mutableSetOf()).mapSuccess { it.distinct() }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
