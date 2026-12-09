package app.mcorg.data.minecraft.extract.loot

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.pipeline.Result
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The chance that a loot holder's conditions pass for the **baseline player** (MCO-647): the right
 * tool for the job, no Silk Touch, no shears, Fortune 0, Looting 0, killing the mob themselves,
 * breaking the block as they would find it to harvest. Before this, no condition was read, so every
 * chance-gated drop was stored as certain: a wither skeleton skull on every kill, an apple from
 * every leaf.
 *
 * Conditions come in two kinds, and the difference is what [chance] returns for them:
 *
 *  - **A roll** (`random_chance`, `table_bonus`, `random_chance_with_enchanted_bonus`): its odds at
 *    level 0, which multiply into the yield.
 *  - **A circumstance** (a Silk Touch pick, shears, a skeleton's arrow, lightning, a biome, a frog):
 *    1 when the baseline player is in it by convention (killed by the player, fishing in open
 *    water), 0 when not. A 0 does not make the item unobtainable, because ores, leaves, ice, coral
 *    and the coloured eggs have no other source at all. A tool the player can simply bring, or a
 *    mob of the right kind they can farm, is read again with [withChoices], and the parser stores
 *    that yield. Anything else — a skeleton's kill, lightning, a biome — is stored as unknown,
 *    which the planner uses only when nothing known can make the item (MCO-651).
 *
 * **Block state has no single default**, so it is decided per property ([BLOCK_STATE]): a crop is
 * mature, a composter full, a vine has berries; a bed drops from its head and a door from its lower
 * half, once; a slab, candle, pickle, petal, snow layer or lichen is the single one a player places.
 * `age` and `level` mean "the highest value this table checks for", which is the mature crop and
 * the full composter in every table that has one.
 *
 * Both spellings are read. Up to 26.2 a holder carries `conditions`, a list, with `condition` as the
 * discriminator. 26.3 carries one `condition` with `type` as the discriminator, wraps several in
 * `all_of`, names tool checks by reference (`minecraft:tool/can_silk_touch`) and renames
 * `block_state_property` to `match_block`. The holder key picks the discriminator, as in
 * [LootNumbers.countAfterFunctions].
 *
 * **An id this does not know fails the file**, as everything in mc-data does: a condition read as
 * "always true" is the silence MCO-567 was about, one level down.
 */
class LootConditions private constructor(
    private val peaks: Map<String, Int>,
    /** The player brings whatever the drop asks for that is theirs to choose ([withChoices]). */
    private val choices: Boolean = false,
    /** Whether a check on the mob's own kind passes; see [forShadowing]. */
    private val mobKinds: Boolean = choices,
) {

    /**
     * The same player having made the choices a drop can ask for (MCO-651): a Silk Touch tool and
     * shears in hand, and farming the kind of mob the drop comes from — the chicken variant that
     * lays blue eggs, the small slime that drops slime balls, the raid captain that drops an
     * ominous bottle. A drop the baseline player misses only for want of one of those has a
     * perfectly known yield once they make it, and that is the number the parser stores, rather
     * than an unknown the engine cannot tell apart from a lightning-strike drop.
     *
     * What is still not a choice: what kills the mob (a skeleton, a frog), how it dies
     * (lightning, a reflected fireball), what it rides, whether it burns, and where it is.
     */
    fun withChoices(): LootConditions = LootConditions(peaks, choices = true)

    /** Whether this is the [withChoices] player, so a referenced table can be read for the same one. */
    val makesChoices: Boolean get() = choices

    /**
     * How these conditions block the `alternatives` children after them. A child for one kind of
     * mob does not block the child for another: the white sheep's child and the black sheep's are
     * different sheep, not a first choice and a fallback. So a check on the mob's kind counts as
     * failing here, while the tool choices still count as made.
     */
    fun forShadowing(): LootConditions = LootConditions(peaks, choices, mobKinds = false)

    /** Conditions for a table inlined into this one: its own peaks, this one's player. */
    fun forTable(table: JsonElement): LootConditions = LootConditions(of(table).peaks, choices, mobKinds)

    /**
     * The chance that [holder]'s conditions all pass for the baseline player, 1.0 when it has none.
     * Null when a chance is given by a number provider that cannot be averaged.
     */
    fun chance(holder: JsonElement, filename: String): Result<ExtractionFailure, Double?> {
        val obj = holder as? JsonObject ?: return Result.success(1.0)
        val list = obj["conditions"]
        val single = obj["condition"]
        val (conditions, discriminator) = when {
            list != null -> (list as? JsonArray
                ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnArray(list, filename))) to "condition"
            single != null -> listOf(single) to "type"
            else -> return Result.success(1.0)
        }
        return allOf(conditions, discriminator, filename)
    }

    private fun allOf(terms: List<JsonElement>, discriminator: String, filename: String): Result<ExtractionFailure, Double?> {
        var product: Double? = 1.0
        for (term in terms) {
            val p = evaluate(term, discriminator, filename)
            if (p is Result.Failure) return p
            product = when (val value = p.getOrThrow()) {
                0.0 -> return Result.success(0.0)
                null -> null
                else -> product?.times(value)
            }
        }
        return Result.success(product)
    }

    private fun anyOf(terms: List<JsonElement>, discriminator: String, filename: String): Result<ExtractionFailure, Double?> {
        var none: Double? = 1.0
        for (term in terms) {
            val p = evaluate(term, discriminator, filename)
            if (p is Result.Failure) return p
            none = when (val value = p.getOrThrow()) {
                1.0 -> return Result.success(1.0)
                null -> null
                else -> none?.times(1 - value)
            }
        }
        return Result.success(none?.let { 1 - it })
    }

    private fun evaluate(condition: JsonElement, discriminator: String, filename: String): Result<ExtractionFailure, Double?> {
        if (condition is JsonPrimitive && condition.isString) return reference(condition.content, condition, filename)
        val obj = condition as? JsonObject
            ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(condition, filename))
        val idElement = obj[discriminator]
            ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, discriminator, filename))
        val id = (idElement as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(idElement.toString(), discriminator, obj, filename))

        val terms = obj["terms"] as? JsonArray
        val missingTerms = Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, "terms", filename))

        return when (id.removePrefix("minecraft:")) {
            "survives_explosion", "killed_by_player" -> Result.success(1.0)
            "random_chance", "random_chance_with_looting" -> number(obj, "chance", filename)
            "random_chance_with_enchanted_bonus" -> number(obj, "unenchanted_chance", filename)
            "table_bonus" -> (obj["chances"] as? JsonArray)?.firstOrNull()
                ?.let { Result.success((it as? JsonPrimitive)?.doubleOrNull) }
                ?: Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, "chances", filename))
            "match_tool" -> matchTool(obj, filename)
            "block_state_property", "match_block" -> blockState(obj, filename)
            "entity_properties" -> Result.success(if (entityIsBaseline(obj) || (mobKinds && isKindOfMob(obj))) 1.0 else 0.0)
            "location_check" -> Result.success(if (isOwnShapeCheck(obj)) 1.0 else 0.0)
            "damage_source_properties" -> Result.success(0.0)
            "inverted" -> obj["term"]
                ?.let { term -> evaluate(term, discriminator, filename).mapSuccess { p -> p?.let { 1 - it } } }
                ?: Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, "term", filename))
            "any_of", "alternative" -> terms?.let { anyOf(it, discriminator, filename) } ?: missingTerms
            "all_of" -> terms?.let { allOf(it, discriminator, filename) } ?: missingTerms
            else -> Result.failure(ExtractionFailure.JsonFailure.UnknownValue(id, discriminator, obj, filename))
        }
    }

    /** 26.3's named predicates. Only the two tool checks appear on a loot holder. */
    private fun reference(id: String, element: JsonElement, filename: String): Result<ExtractionFailure, Double?> =
        when (id.removePrefix("minecraft:")) {
            "tool/can_shear", "tool/can_silk_touch" -> Result.success(if (choices) 1.0 else 0.0)
            else -> Result.failure(ExtractionFailure.JsonFailure.UnknownValue(id, "condition", element, filename))
        }

    private fun number(obj: JsonObject, key: String, filename: String): Result<ExtractionFailure, Double?> {
        val element = obj[key] ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(obj, key, filename))
        return Result.success(LootNumbers.average(element))
    }

    /**
     * Silk Touch and shears are a choice the baseline player has not made, and the [withChoices]
     * player has. A pickaxe is the right
     * tool for an amethyst cluster (`cluster_max_harvestables`); breaking a decorated pot by hand
     * keeps it whole, where a tool in `breaks_decorated_pots` shatters it into sherds.
     */
    private fun matchTool(obj: JsonObject, filename: String): Result<ExtractionFailure, Double?> {
        val predicate = obj["predicate"].toString()
        return when {
            "silk_touch" in predicate || "minecraft:shears" in predicate -> Result.success(if (choices) 1.0 else 0.0)
            "breaks_decorated_pots" in predicate -> Result.success(0.0)
            "cluster_max_harvestables" in predicate -> Result.success(1.0)
            else -> Result.failure(ExtractionFailure.JsonFailure.UnknownValue(predicate, "match_tool predicate", obj, filename))
        }
    }

    private fun blockState(obj: JsonObject, filename: String): Result<ExtractionFailure, Double?> {
        val state = (obj["properties"] ?: obj["state"]) as? JsonObject ?: return Result.success(1.0)
        for ((property, valueElement) in state) {
            val value = (valueElement as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: return Result.failure(ExtractionFailure.JsonFailure.UnsupportedType(valueElement.toString(), property, obj, filename))
            val rule = BLOCK_STATE[property]
                ?: return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(property, "block state property", obj, filename))
            if (!rule(value, peaks[property])) return Result.success(0.0)
        }
        return Result.success(1.0)
    }

    companion object {
        /** Conditions read in isolation, without a table's peaks: every `age` and `level` check is false. */
        val NONE = LootConditions(emptyMap())

        /** Ready to read the conditions in [table], whose crop ages and composter levels it scans for first. */
        fun of(table: JsonElement): LootConditions = LootConditions(buildMap { collectPeaks(table, this) })

        private val PEAKED = setOf("age", "level")

        /**
         * One rule per block-state property seen on a loot holder in 1.18–26.4: does the block as the
         * baseline player breaks it have this value? `peak` is the highest value the table checks for.
         */
        private val BLOCK_STATE: Map<String, (value: String, peak: Int?) -> Boolean> = buildMap {
            for (p in PEAKED) put(p) { v, peak -> v.toIntOrNull() == peak }                       // mature crop, full composter
            put("half") { v, _ -> v == "lower" }                                                   // doors, tall plants
            put("part") { v, _ -> v == "head" }                                                    // beds
            put("bottom") { v, _ -> v == "true" }                                                  // pale moss carpet
            put("berries") { v, _ -> v == "true" }                                                 // cave vines
            put("unstable") { v, _ -> v == "false" }                                               // tnt
            put("cracked") { v, _ -> v == "false" }                                                // decorated pot
            put("type") { v, _ -> v != "double" }                                                  // slabs
            for (p in listOf("candles", "pickles", "flower_amount", "segment_amount", "layers")) {
                put(p) { v, _ -> v == "1" }                                                        // one placed
            }
            put("down") { v, _ -> v == "true" }                                                    // lichen-likes: one face,
            for (p in listOf("up", "north", "south", "east", "west")) put(p) { v, _ -> v == "false" } // on the floor
        }

        private fun collectPeaks(node: JsonElement, into: MutableMap<String, Int>) {
            when (node) {
                is JsonArray -> node.forEach { collectPeaks(it, into) }
                is JsonObject -> {
                    val id = ((node["condition"] ?: node["type"]) as? JsonPrimitive)?.content?.removePrefix("minecraft:")
                    if (id == "block_state_property" || id == "match_block") {
                        val state = (node["properties"] ?: node["state"]) as? JsonObject
                        state?.forEach { (property, value) ->
                            val n = (value as? JsonPrimitive)?.intOrNull
                            if (property in PEAKED && n != null) into.merge(property, n, ::maxOf)
                        }
                    }
                    node.values.forEach { collectPeaks(it, into) }
                }
                else -> Unit
            }
        }

        /** An entity check the baseline player passes: any entity at all, or a hook in open water. */
        private fun entityIsBaseline(obj: JsonObject): Boolean {
            val predicate = obj["predicate"] as? JsonObject ?: return false
            if (predicate.isEmpty()) return true
            val hook = (predicate["minecraft:type_specific/fishing_hook"]
                ?: (predicate["type_specific"] as? JsonObject)
                ?: predicate["fishing_hook"]) as? JsonObject
            return predicate.size == 1 && hook != null && (hook["in_open_water"] as? JsonPrimitive)?.content == "true"
        }

        /**
         * A check on what the mob itself is — its variant or colour, its size, a raid captain,
         * which mob — rather than on what happens to it. Spelled `components`/`type_specific`/
         * `type` up to 26.2 and with a `minecraft:` prefix (`minecraft:type_specific/cube_mob`)
         * from 26.3.
         */
        private fun isKindOfMob(obj: JsonObject): Boolean {
            if ((obj["entity"] as? JsonPrimitive)?.content != "this") return false
            val keys = (obj["predicate"] as? JsonObject)?.keys ?: return false
            return keys.isNotEmpty() && keys.all { key ->
                val bare = key.removePrefix("minecraft:")
                bare == "components" || bare == "type" || bare == "entity_type" || bare.startsWith("type_specific")
            }
        }

        /** A tall plant checking its other half is there — true of the block as it grows — not a biome. */
        private fun isOwnShapeCheck(obj: JsonObject): Boolean =
            (obj["predicate"] as? JsonObject)?.keys == setOf("block")
    }
}
