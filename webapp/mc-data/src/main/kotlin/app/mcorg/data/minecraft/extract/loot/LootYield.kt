package app.mcorg.data.minecraft.extract.loot

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.pipeline.Result
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.floor

/**
 * One parsed loot entry: its selection [weight] within the pool, and the items
 * it drops when selected.
 */
data class LootEntry(
    val weight: Double,
    val drops: List<LootDrop>,
    /**
     * The chance the entry's own conditions pass for the baseline player ([LootConditions]); null
     * when it cannot be known. An entry whose conditions fail is not in the pool's draw at all, so
     * this decides its weight's share as well as its yield.
     */
    val chance: Double? = 1.0,
) {
    companion object {
        val EMPTY = LootEntry(weight = 1.0, drops = emptyList())
    }
}

/**
 * One item an entry can drop. [countPerSelection] is the average amount when
 * the entry is selected (rolls and weights are applied at the pool level);
 * null means the amount or probability could not be determined — the item is
 * still recorded as obtainable, just without a yield estimate.
 */
data class LootDrop(
    val itemId: String,
    val countPerSelection: Double?
)

internal object LootNumbers {

    /**
     * Average of a loot-table number provider: a plain number, a {min,max} range (uniform), a
     * {type: constant|uniform|binomial, ...} object. Null when the shape is unrecognized
     * (score-based, storage-based).
     *
     * A uniform range that reaches below zero is averaged the way the game draws a count: an
     * integer from `floor(min)` to `floor(max)`, with anything below zero dropping nothing. So
     * -1..1 averages 1/3, not 0, and a spider's eye is not an unknown (MCO-647). Ranges that stay
     * at or above zero keep the plain midpoint, which is the same number for the integer draws
     * and is what a `chance` or `rolls` range needs.
     */
    fun average(element: JsonElement?, clampDraws: Boolean = true): Double? = when (element) {
        null -> null
        is JsonPrimitive -> element.doubleOrNull
        is JsonObject -> {
            val type = (element["type"] as? JsonPrimitive)?.content?.removePrefix("minecraft:")
            val value = (element["value"] as? JsonPrimitive)?.doubleOrNull
            val min = (element["min"] as? JsonPrimitive)?.doubleOrNull
            val max = (element["max"] as? JsonPrimitive)?.doubleOrNull
            when {
                type == "binomial" -> {
                    val n = (element["n"] as? JsonPrimitive)?.doubleOrNull
                    val p = (element["p"] as? JsonPrimitive)?.doubleOrNull
                    if (n != null && p != null) n * p else null
                }
                value != null -> value
                clampDraws && min != null && max != null && min < 0 -> {
                    val draws = floor(min).toInt()..floor(max).toInt()
                    draws.sumOf { maxOf(it, 0) }.toDouble() / draws.count()
                }
                min != null && max != null -> (min + max) / 2.0
                else -> null
            }
        }
        else -> null
    }

    /**
     * Average drop count after an entry's modifiers, starting from one item. See [applyModifiers].
     */
    fun countAfterFunctions(
        entry: JsonElement,
        filename: String,
        conditions: LootConditions = LootConditions.NONE,
    ): Result<ExtractionFailure, Double?> = applyModifiers(entry, 1.0, conditions, filename)

    /**
     * Average count after [holder]'s modifiers run on a stack of [count] (applied in order). An
     * entry, a pool and a whole table can each carry modifiers, and they run in that order on what
     * the entry drops. Only two change the count: `set_count` (`add: true` adds to the running
     * count) and `apply_bonus` at Fortune 0 ([fortuneZeroBonus]). A modifier with conditions
     * applies with the chance [conditions] gives them, so a slab's "2 if double" does not apply to
     * the single slab a player places (MCO-647). A count below zero drops nothing, as in the game.
     * Null when a count provider is unrecognized.
     *
     * 26.3 renamed the holder `functions` -> `modifier`, renamed the discriminator
     * inside it `function` -> `type`, and let a lone modifier be written inline as an
     * object instead of a one-element list (724 of 1098 holders in 26.3's data are
     * objects). Both spellings are read, and the holder key picks its own
     * discriminator rather than the two being tried interchangeably.
     *
     * **This one fails silently, which is why it is read rather than rejected**
     * (MCO-567): an unread holder is not a parse error, it just leaves the count at
     * the 1.0 default. 26.3 has 557 `set_count` modifiers, so reading only
     * `functions` would have quietly reported a flat 1.0 yield for every one of them
     * while the suite stayed green on the two loud failures either side of it.
     *
     * So a holder that is there but cannot be read fails the file (MCO-648): a holder that is
     * neither a list nor an object, a modifier that is not an object, or a modifier whose
     * discriminator is not a string under the key its holder implies. Each of those used to
     * be skipped, leaving the count at 1.0 — the same silence, one level down. An unknown
     * *count provider* is different: it is read correctly and its average is genuinely not
     * known, so it stays a null (unknown) yield rather than a failure.
     */
    fun applyModifiers(
        holder: JsonElement,
        count: Double?,
        conditions: LootConditions,
        filename: String,
    ): Result<ExtractionFailure, Double?> {
        val obj = holder as? JsonObject ?: return Result.success(count)
        val (holderKey, discriminator) = when {
            obj["modifier"] != null -> "modifier" to "type"        // 26.3+
            obj["functions"] != null -> "functions" to "function"  // <= 26.2
            else -> return Result.success(count)
        }
        val modifiers = when (val modifierHolder = obj.getValue(holderKey)) {
            is JsonArray -> modifierHolder
            is JsonObject -> listOf(modifierHolder)
            else -> return Result.failure(
                ExtractionFailure.JsonFailure.UnsupportedType(modifierHolder.javaClass.simpleName, holderKey, obj, filename)
            )
        }
        var running: Double? = count
        for (modifier in modifiers) {
            val modifierObj = modifier as? JsonObject
                ?: return Result.failure(ExtractionFailure.JsonFailure.NotAnObject(modifier, filename))
            val idElement = modifierObj[discriminator]
                ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(modifierObj, discriminator, filename))
            val id = (idElement as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: return Result.failure(
                    ExtractionFailure.JsonFailure.UnknownValue(idElement.toString(), discriminator, modifierObj, filename)
                )
            val applied: Double? = when (id) {
                "minecraft:set_count" -> {
                    val countElement = modifierObj["count"]
                        ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(modifierObj, "count", filename))
                    // An unknown provider makes the count unknown, but the remaining modifiers are still checked.
                    val add = (modifierObj["add"] as? JsonPrimitive)?.content == "true"
                    // An added draw below zero takes items away, so only a count that replaces is clamped.
                    val avg = average(countElement, clampDraws = !add)
                    when {
                        avg == null -> null
                        add -> running?.plus(avg)
                        else -> avg
                    }
                }
                "minecraft:apply_bonus" -> {
                    val bonus = fortuneZeroBonus(modifierObj, filename)
                    if (bonus is Result.Failure) return bonus
                    running?.plus(bonus.getOrThrow())
                }
                else -> continue
            }
            val chance = conditions.chance(modifierObj, filename)
            if (chance is Result.Failure) return chance
            running = when (val p = chance.getOrThrow()) {
                1.0 -> applied
                0.0 -> running
                null -> null
                else -> if (applied == null || running == null) null else p * applied + (1 - p) * running
            }
        }
        return Result.success(running?.let { maxOf(it, 0.0) })
    }

    /**
     * What `apply_bonus` adds at Fortune 0. `binomial_with_bonus_count` still draws `extra` times
     * at `probability` — that is a mature crop's extra seeds — while `uniform_bonus_count` and
     * `ore_drops` add nothing without the enchantment.
     */
    private fun fortuneZeroBonus(modifier: JsonObject, filename: String): Result<ExtractionFailure, Double> {
        val formula = (modifier["formula"] as? JsonPrimitive)?.content
            ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(modifier, "formula", filename))
        return when (formula.removePrefix("minecraft:")) {
            "binomial_with_bonus_count" -> {
                val parameters = modifier["parameters"] as? JsonObject
                val extra = (parameters?.get("extra") as? JsonPrimitive)?.doubleOrNull
                val probability = (parameters?.get("probability") as? JsonPrimitive)?.doubleOrNull
                if (extra == null || probability == null) {
                    Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(modifier, "parameters", filename))
                } else {
                    Result.success(extra * probability)
                }
            }
            "uniform_bonus_count", "ore_drops" -> Result.success(0.0)
            else -> Result.failure(ExtractionFailure.JsonFailure.UnknownValue(formula, "formula", modifier, filename))
        }
    }

    fun weightOf(entry: JsonElement): Double =
        ((entry as? JsonObject)?.get("weight") as? JsonPrimitive)?.doubleOrNull ?: 1.0

    /** Sums yield contributions; an unknown contribution keeps any known signal. */
    fun combine(a: Double?, b: Double?): Double? = when {
        a == null -> b
        b == null -> a
        else -> a + b
    }
}
