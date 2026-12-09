package app.mcorg.data.minecraft.extract.loot

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import app.mcorg.data.minecraft.ServerPathResolvers
import app.mcorg.data.minecraft.extract.ExtractionContext
import app.mcorg.data.minecraft.extract.VariantModifiers
import app.mcorg.data.minecraft.extract.arrayResult
import app.mcorg.data.minecraft.extract.getResult
import app.mcorg.data.minecraft.extract.objectResult
import app.mcorg.data.minecraft.extract.primitiveResult
import app.mcorg.data.minecraft.failure.ExtractionFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.nio.file.Path

/**
 * Parses a loot table into a [ResourceSource]. Tables, pools, and entries are mutually
 * recursive in the format (a `loot_table` entry can reference or inline another table),
 * so all three levels live in this one class.
 */
class LootTableParser(
    private val path: Path,
    private val version: MinecraftVersion.Release,
    /** Resolves item variants (MCO-444); without it every drop keeps the id its entry names. */
    private val context: ExtractionContext? = null,
) {
    private val logger = LoggerFactory.getLogger(LootTableParser::class.java)

    /**
     * [choices] reads the table for one player only — the baseline one (`false`) or the one who
     * made the drop's choices (`true`) — which is how a referenced table is read inside the
     * matching pass of its parent. Null, the default for a table read on its own, reads it for
     * both and keeps the baseline yield wherever there is one.
     */
    suspend fun parse(
        json: JsonElement,
        filename: String,
        ancestry: List<String> = emptyList(),
        choices: Boolean? = null,
    ): Result<ExtractionFailure, ResourceSource> {
        val type = json.objectResult(filename)
            .flatMap { it.getResult("type", filename) }
            .flatMap { it.primitiveResult(filename) }
            .map { primitive ->
                ResourceSource.SourceType.of(primitive.content).also { resolved ->
                    if (resolved == ResourceSource.SourceType.UNKNOWN) {
                        logger.warn("Unknown ResourceSource.SourceType id '${primitive.content}' in loot file: $filename")
                    }
                }
            }

        if (type is Result.Failure) {
            logger.warn("Error parsing type from loot file: $filename")
            return type
        }

        if (json is JsonObject && json.jsonObject["pools"] == null) {
            // Loot table with no pools produces no items
            return Result.success(ResourceSource(
                type = type.getOrThrow(),
                filename = filename,
                producedItems = emptyList()
            ))
        }

        val result = json.objectResult(filename)
            .flatMap { it.getResult("pools", filename) }
            .flatMap { it.arrayResult(filename) }
            .flatMap { pools ->
                val baseline = LootConditions.of(json)
                when (choices) {
                    false -> parsePools(pools, filename, ancestry, baseline, table = json)
                    true -> parsePools(pools, filename, ancestry, baseline.withChoices(), table = json)
                    null -> parsePools(pools, filename, ancestry, baseline, table = json).flatMap { yields ->
                        parsePools(pools, filename, ancestry, baseline.withChoices(), table = json)
                            .mapSuccess { withChoices -> preferBaseline(yields, withChoices) }
                    }
                }
            }

        if (result is Result.Failure) {
            logger.warn("Error parsing entries from loot file: $filename")

            return result
        }

        return Result.success(ResourceSource(
            type = type.getOrThrow(),
            filename = filename,
            producedItems = result.getOrThrow().map { (id, expectedYield) ->
                val quantity = expectedYield?.takeIf { it > 0 }
                    ?.let { ResourceQuantity.ExpectedYield(it) }
                    ?: ResourceQuantity.Unknown
                if (id.startsWith("#")) {
                    MinecraftTag(
                        id = id,
                        name = "",
                        content = emptyList()
                    ) to quantity
                } else {
                    Item(
                        id = id,
                        name = ""
                    ) to quantity
                }
            }
        ))
    }

    /**
     * Aggregates a table's pools into expected yield per item id for the baseline player
     * ([LootConditions]). Each roll selects one entry, weighted by entry weight among the entries
     * whose conditions pass, so an item's yield is
     * `P(pool) * E[rolls] * E[entry's share of the draw] * E[countPerSelection]`, summed across
     * pools. The count has the pool's and then the [table]'s own modifiers applied on top of the
     * entry's: a sweet berry bush writes its 2..3 on the pool, not on the berries.
     *
     * Null yield = obtainable, amount unknown: an unrecognized number provider, a nested unknown,
     * or a drop this player only gets under a circumstance ([LootConditions] gives it a chance of
     * 0). [parse] reads a table once for the baseline player and once [LootConditions.withChoices].
     */
    suspend fun parsePools(
        pools: JsonArray,
        filename: String,
        ancestry: List<String> = emptyList(),
        conditions: LootConditions = LootConditions.of(pools),
        table: JsonElement? = null,
    ): Result<ExtractionFailure, Map<String, Double?>> {
        val yields = mutableMapOf<String, Double?>()
        fun record(itemId: String, contribution: Double?) {
            val known = contribution?.takeIf { it > 0 }
            yields[itemId] = if (itemId in yields) LootNumbers.combine(yields.getValue(itemId), known) else known
        }
        pools.forEach { pool ->
            val entriesResult = pool.objectResult(filename)
                .flatMap { it.getResult("entries", filename) }
                .flatMap { it.arrayResult(filename) }
                .flatMap { parseEntries(it, filename, ancestry, conditions) }
            if (entriesResult is Result.Failure) {
                logger.warn("Error parsing pool entries from loot file: $filename")
                return entriesResult
            }
            val poolChance = conditions.chance(pool, filename)
            if (poolChance is Result.Failure) return poolChance

            val entries = entriesResult.getOrThrow()
            val rollsAverage = LootNumbers.average((pool as? JsonObject)?.get("rolls")) ?: 1.0
            val shares = drawShares(entries)

            // A pool or a whole table can set the potion for every entry in it (buried treasure's
            // water-breathing potions do).
            val outerModifiers = VariantModifiers.modifiersOf(pool) + VariantModifiers.modifiersOf(table)

            for ((entry, share) in entries.zip(shares)) {
                for (drop in entry.drops) {
                    var count = LootNumbers.applyModifiers(pool, drop.countPerSelection, conditions, filename)
                    if (count is Result.Success && table != null) {
                        count = LootNumbers.applyModifiers(table, count.value, conditions, filename)
                    }
                    if (count is Result.Failure) return count
                    val perAttempt = listOf(poolChance.getOrThrow(), rollsAverage, share, count.getOrThrow())
                    val yield = if (perAttempt.any { it == null }) null else perAttempt.fold(1.0) { a, b -> a * b!! }
                    when (val variants = variantsOf(drop.itemId, outerModifiers, filename)) {
                        is Result.Failure -> return variants
                        is Result.Success -> variants.value.forEach { (id, part) -> record(id, yield?.times(part)) }
                    }
                }
            }
        }
        return Result.success(yields)
    }

    /**
     * The baseline player's yield where they get the item at all; otherwise what a player who made
     * the drop's choices gets — the tool, the kind of mob ([LootConditions.withChoices], MCO-651).
     * Only a drop neither of them gets — one that needs a lightning strike, a skeleton's arrow, a
     * frog — stays unknown, so "unknown" means one thing to the engine: a rate that depends on a
     * circumstance, not on a choice.
     */
    private fun preferBaseline(baseline: Map<String, Double?>, withChoices: Map<String, Double?>): Map<String, Double?> =
        (baseline.keys + withChoices.keys).associateWith { id ->
            baseline[id]?.takeIf { it > 0 } ?: withChoices[id]?.takeIf { it > 0 }
        }

    /**
     * Each entry's expected share of one draw. The game leaves an entry whose conditions fail out
     * of the draw before weighing, so its weight does not dilute the others: a fishing cast in
     * open water draws treasure, and one elsewhere draws only fish and junk. Every chance in
     * 1.18–26.4's multi-entry pools is 0 or 1 for the baseline player, but a fractional one is
     * averaged over which of the uncertain entries are in. An entry of unknown chance stays in
     * the draw with an unknown share.
     */
    private fun drawShares(entries: List<LootEntry>): List<Double?> {
        val certainWeight = entries.filter { it.chance == 1.0 }.sumOf { it.weight }
        val uncertain = entries.indices.filter { entries[it].chance.let { c -> c != null && c > 0.0 && c < 1.0 } }
        val unknownWeight = entries.filter { it.chance == null }.sumOf { it.weight }
        if (uncertain.size > MAX_ENUMERATED_ENTRIES) {
            // Too many to enumerate: each entry against the others' expected weight. Exact for one
            // uncertain entry, close for several, and never a 2^k walk over a large pool.
            val expectedOthers = certainWeight + unknownWeight + uncertain.sumOf { entries[it].chance!! * entries[it].weight }
            return entries.map { entry ->
                when (val p = entry.chance) {
                    null -> null
                    0.0 -> 0.0
                    1.0 -> entry.weight / expectedOthers
                    else -> p * entry.weight / (expectedOthers - p * entry.weight + entry.weight)
                }
            }
        }
        val expected = DoubleArray(entries.size)
        // Enumerate which uncertain entries are in the draw: 2^k, k at most MAX_ENUMERATED_ENTRIES.
        for (mask in 0 until (1 shl uncertain.size)) {
            var probability = 1.0
            var weight = certainWeight + unknownWeight
            uncertain.forEachIndexed { bit, i ->
                val p = entries[i].chance!!
                if (mask and (1 shl bit) != 0) { probability *= p; weight += entries[i].weight } else probability *= 1 - p
            }
            if (weight <= 0.0) continue
            for (i in entries.indices) {
                val inDraw = entries[i].chance == 1.0 || entries[i].chance == null ||
                    (i in uncertain && mask and (1 shl uncertain.indexOf(i)) != 0)
                if (inDraw) expected[i] += probability * entries[i].weight / weight
            }
        }
        return entries.indices.map { i -> if (entries[i].chance == null) null else expected[i] }
    }

    suspend fun parseEntries(
        entries: JsonArray,
        filename: String,
        ancestry: List<String> = emptyList(),
        conditions: LootConditions = LootConditions.of(entries),
    ): Result<ExtractionFailure, List<LootEntry>> {
        val mappedEntries = entries.map { entry -> parseEntry(entry, filename, ancestry, conditions) }
        return if (mappedEntries.any { it is Result.Failure }) {
            Result.failure(ExtractionFailure.Multiple(mappedEntries.filter { it is Result.Failure }.mapNotNull { it.errorOrNull() }))
        } else {
            Result.success(mappedEntries.filterIsInstance<Result.Success<LootEntry>>().map { it.value })
        }
    }

    suspend fun parseEntry(
        entry: JsonElement,
        filename: String,
        ancestry: List<String> = emptyList(),
        conditions: LootConditions = LootConditions.of(entry),
    ): Result<ExtractionFailure, LootEntry> {
        val type = entry.objectResult(filename)
            .flatMap { it.getResult("type", filename) }
            .flatMap { it.primitiveResult(filename) }
            .mapSuccess { it.content }

        if (type is Result.Failure) {
            logger.warn("Error parsing entry type in loot table for file: $filename")
            return type
        }

        val parsed = when (val typeValue = type.getOrThrow()) {
            "minecraft:empty" -> parseEmpty(entry)
            "minecraft:item" -> parseItem(entry, filename, conditions)
            "minecraft:dynamic" -> parseDynamic(entry, filename)
            "minecraft:tag" -> parseTag(entry, filename, conditions)
            "minecraft:alternatives" -> parseAlternatives(entry, filename, ancestry, conditions)
            "minecraft:loot_table" -> parseLootTable(entry, filename, ancestry, conditions)
            else -> {
                logger.warn("Unknown loot table type: $typeValue in file: $filename")
                Result.failure(ExtractionFailure.JsonFailure.UnknownValue(typeValue, "loot table type", entry, filename))
            }
        }
        return parsed.flatMap { parsedEntry ->
            conditions.chance(entry, filename).mapSuccess { chance -> parsedEntry.copy(chance = chance) }
        }
    }

    fun parseEmpty(entry: JsonElement): Result<ExtractionFailure, LootEntry> {
        return Result.success(LootEntry(weight = LootNumbers.weightOf(entry), drops = emptyList()))
    }

    suspend fun parseItem(
        item: JsonElement,
        filename: String,
        conditions: LootConditions = LootConditions.of(item),
    ): Result<ExtractionFailure, LootEntry> {
        val name = item.jsonObject
            .getResult("name", filename)
            .flatMap { it.primitiveResult(filename) }
            .flatMap { primitive ->
                LootNumbers.countAfterFunctions(item, filename, conditions).flatMap { count ->
                    variantsOf(primitive.content, VariantModifiers.modifiersOf(item), filename).mapSuccess { variants ->
                        LootEntry(
                            weight = LootNumbers.weightOf(item),
                            drops = variants.map { (id, part) -> LootDrop(id, count?.times(part)) }
                        )
                    }
                }
            }

        if (name is Result.Failure) {
            logger.warn("Error parsing item in loot table for file: $filename")
        }

        return name
    }

    /** The variants [itemId] becomes under [modifiers], each with its share; itself when none apply. */
    private fun variantsOf(
        itemId: String,
        modifiers: List<JsonObject>,
        filename: String,
    ): Result<ExtractionFailure, List<Pair<String, Double>>> {
        if (context == null || !VariantModifiers.mayChange(itemId, modifiers)) return Result.success(listOf(itemId to 1.0))
        return VariantModifiers.resolve(itemId, modifiers, context, filename)
    }

    suspend fun parseDynamic(dynamic: JsonElement, filename: String): Result<ExtractionFailure, LootEntry> {
        val name = dynamic.jsonObject
            .getResult("name", filename)
            .flatMap { it.primitiveResult(filename) }
            .mapSuccess { it.content }

        when (name) {
            is Result.Failure -> {
                logger.warn("Error parsing dynamic entry in loot table for file: $filename")
                return name
            }
            is Result.Success -> {
                when (val value = name.value) {
                    "minecraft:contents" -> {
                        // Cannot determine item ids from dynamic contents. Usually used in shulker boxes.
                        return parseEmpty(dynamic)
                    }
                    "minecraft:sherds" -> {
                        return Result.success(
                            LootEntry(
                                weight = LootNumbers.weightOf(dynamic),
                                drops = listOf(LootDrop("#minecraft:decorated_pot_sherds", null))
                            )
                        )
                    }
                    else -> {
                        logger.warn("Unhandled dynamic entry '${name.value}' in loot table for file: $filename")
                        return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(value, "name", dynamic, filename))
                    }
                }
            }
        }
    }

    /**
     * A tag entry names its tag under `items` from 26.3 on, `tag` or `name` before it —
     * and 26.3 writes the `#` prefix into the value where older versions left it off
     * (`"#minecraft:creeper_drop_music_discs"` vs `"minecraft:creeper_drop_music_discs"`).
     * Both halves matter: reading the new key but keeping the unconditional `#` would
     * yield `##minecraft:…`, an id that matches no tag and fails no parse — MCO-567.
     */
    suspend fun parseTag(
        tag: JsonElement,
        filename: String,
        conditions: LootConditions = LootConditions.of(tag),
    ): Result<ExtractionFailure, LootEntry> {
        val name = tag.jsonObject
            .getResult("items", filename)
            .recover { tag.jsonObject.getResult("tag", filename) }
            .recover { tag.jsonObject.getResult("name", filename) }
            .flatMap { it.primitiveResult(filename) }
            .flatMap { primitive ->
                val tagId = primitive.content.let { if (it.startsWith("#")) it else "#$it" }
                LootNumbers.countAfterFunctions(tag, filename, conditions).mapSuccess { count ->
                    LootEntry(
                        weight = LootNumbers.weightOf(tag),
                        drops = listOf(LootDrop(tagId, count))
                    )
                }
            }

        if (name is Result.Failure) {
            logger.warn("Error parsing tag in loot table for file: $filename")
        }

        return name
    }

    /**
     * Alternatives select the first child whose conditions pass. For the baseline player a child
     * is reached only when every child before it failed, so child `i` drops with chance
     * `p_i * product(1 - p_j)` over the children before it: on gravel, flint at 0.1 and gravel at
     * the remaining 0.9. With every chance 0 or 1 that is simply the first child that passes —
     * the mature wheat, not the seed fallback.
     *
     * A child that is never reached (a Silk Touch child, a child after one that always passes)
     * keeps its items as obtainable with unknown yield, as do the children after one whose
     * chance is unknown. A child for one kind of mob does not stand in front of the next kind
     * ([LootConditions.forShadowing]): the sheep's colours are sixteen sheep, not a fallback chain.
     */
    private suspend fun parseAlternatives(
        alternatives: JsonElement,
        filename: String,
        ancestry: List<String>,
        conditions: LootConditions,
    ): Result<ExtractionFailure, LootEntry> {
        val childJson = alternatives.jsonObject.getResult("children", filename)
            .flatMap { it.arrayResult(filename) }
        if (childJson is Result.Failure) {
            logger.warn("Error parsing alternatives children in loot table for file: $filename")
            return childJson
        }
        val children = parseEntries(childJson.getOrThrow(), filename, ancestry, conditions)
        if (children is Result.Failure) {
            logger.warn("Error parsing alternatives children in loot table for file: $filename")
            return children
        }
        val shadowing = conditions.forShadowing()

        var unreached: Double? = 1.0
        val drops = children.getOrThrow().zip(childJson.getOrThrow()).flatMap { (child, json) ->
            val reach = child.chance?.let { p -> unreached?.times(p) }
            val shadow = shadowing.chance(json, filename)
            if (shadow is Result.Failure) return shadow
            unreached = shadow.getOrThrow()?.let { p -> unreached?.times(1 - p) }
            child.drops.map { drop ->
                drop.copy(countPerSelection = reach?.takeIf { it > 0 }?.let { r -> drop.countPerSelection?.times(r) })
            }
        }

        return Result.success(
            LootEntry(
                weight = LootNumbers.weightOf(alternatives),
                drops = drops,
            )
        )
    }

    private suspend fun parseLootTable(
        lootTable: JsonElement,
        filename: String,
        ancestry: List<String>,
        conditions: LootConditions,
    ): Result<ExtractionFailure, LootEntry> {
        val weight = LootNumbers.weightOf(lootTable)
        val value = lootTable.jsonObject.getResult("value", filename)
            .recover { lootTable.jsonObject.getResult("name", filename) }

        if (value is Result.Failure) {
            logger.warn("Error parsing loot_table value in loot table for file: $filename")
            return value
        }

        return when (val element = value.getOrThrow()) {
            is JsonPrimitive -> {
                val reference = element.content
                if (reference.contains("/")) {
                    parseReferencedTable(reference, weight, filename, ancestry, conditions.makesChoices)
                } else {
                    LootNumbers.countAfterFunctions(lootTable, filename, conditions).mapSuccess { count ->
                        LootEntry(weight, listOf(LootDrop(reference, count)))
                    }
                }
            }
            is JsonObject -> element.jsonObject.getResult("pools", filename)
                .flatMap { it.arrayResult(filename) }
                .flatMap { parsePools(it, filename, ancestry, conditions.forTable(element), table = element) }
                .mapSuccess { yields ->
                    LootEntry(weight, yields.map { (id, expected) -> LootDrop(id, expected) })
                }
            else -> {
                logger.warn("Unknown loot_table value type in file: $filename")
                Result.failure(
                    ExtractionFailure.JsonFailure.UnsupportedType(
                        element.javaClass.simpleName, "{value,name}", lootTable, filename
                    )
                )
            }
        }
    }

    /**
     * [ancestry] is the chain of references being read on the way here. It is a parameter rather
     * than a field because one parser serves every loot file of a version, in parallel. A
     * reference already in it is a cycle, which used to recurse until the stack went (MCO-648).
     * Reading the same table twice from one parent is not a cycle and is not refused.
     */
    private suspend fun parseReferencedTable(
        reference: String,
        weight: Double,
        filename: String,
        ancestry: List<String>,
        choices: Boolean,
    ): Result<ExtractionFailure, LootEntry> {
        if (reference in ancestry) {
            val chain = ancestry.dropWhile { it != reference } + reference
            logger.warn("Loot table reference cycle ${chain.joinToString(" -> ")} in file: $filename")
            return Result.failure(ExtractionFailure.LootTableCycle(chain, filename))
        }
        val lootTablePath = findLootTableFilePath(reference)
        val content = try {
            withContext(Dispatchers.IO) {
                runInterruptible {
                    lootTablePath.toFile().readText()
                }
            }
        } catch (e: Exception) {
            logger.error("Error reading loot table file at $lootTablePath for file: $filename", e)
            return Result.failure(ExtractionFailure.FileReadFailure(reference))
        }

        val referencedJson = try {
            Json.parseToJsonElement(content)
        } catch (e: Exception) {
            logger.error("Error parsing JSON from referenced loot table at $lootTablePath for file: $filename", e)
            return Result.failure(ExtractionFailure.JsonFailure.ParseError(content, lootTablePath.toFile().name))
        }

        val sources = parse(referencedJson, lootTablePath.toFile().name, ancestry + reference, choices)
        if (sources is Result.Failure) {
            logger.warn("Error parsing referenced loot table file at $lootTablePath for file: $filename")
            return sources
        }

        val source = sources.getOrThrow()
        val drops = source.producedItems.map { (item, quantity) ->
            LootDrop(item.id, (quantity as? ResourceQuantity.ExpectedYield)?.expected)
        } + source.requiredItems.map { (item, _) -> LootDrop(item.id, null) }

        return Result.success(LootEntry(weight, drops))
    }

    private fun findLootTableFilePath(itemId: String): Path {
        val relativePath = itemId
            .removePrefix("minecraft:")
            .replace(":", "/") + ".json"
        return ServerPathResolvers.resolveLootTablesPath(path, version)
            .resolve(relativePath)
    }

    private companion object {
        /** Entries of fractional chance in one pool beyond which the draw is approximated. */
        const val MAX_ENUMERATED_ENTRIES = 12
    }

}
