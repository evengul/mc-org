package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.pipeline.Result
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Which variant ([ItemVariant]) a stack becomes once its item modifiers have run (MCO-444).
 *
 * A loot entry or a trade names `minecraft:potion`, `minecraft:book` and so on, and a modifier
 * writes the component that tells variants apart. The result is a share per id, summing to 1:
 *
 * - `set_potion` names one potion: that variant, share 1.
 * - `set_random_potion` and `enchant_randomly` roll: every option is equally likely, as in the
 *   game, and `enchant_randomly` then rolls the level uniformly from 1 to the maximum. Each
 *   (enchantment, level) gets its share of the yield, so a specific book costs what fishing for it
 *   among the others costs.
 * - `set_enchantments` with one enchantment at a fixed level: that book.
 * - Enchanting a `minecraft:book` turns it into an enchanted book, as the game does. A book the
 *   modifiers enchant in a way this does not model (`enchant_with_levels` runs the enchanting-table
 *   algorithm; `set_enchantments` with several enchantments) becomes the bare
 *   `minecraft:enchanted_book`, an enchanted book whose enchantment is not known.
 *
 * Every other modifier leaves the id alone; enchanting gear is not a variant here.
 */
object VariantModifiers {
    private const val BOOK = "minecraft:book"

    /**
     * The modifiers on a loot entry, pool or table, or a trade's `given_item_modifiers` — every
     * spelling [LootNumbers.applyModifiers] reads: the `functions` list before 26.3, `modifier`
     * (a list, or one object inline) after it.
     */
    fun modifiersOf(holder: JsonElement?, key: String? = null): List<JsonObject> {
        val obj = holder as? JsonObject ?: return emptyList()
        val element = when {
            key != null -> obj[key]
            obj["functions"] != null -> obj["functions"]
            else -> obj["modifier"]
        }
        return when (element) {
            is JsonArray -> element.filterIsInstance<JsonObject>()
            is JsonObject -> listOf(element)
            else -> emptyList()
        }
    }

    fun resolve(
        itemId: String,
        modifiers: List<JsonObject>,
        context: ExtractionContext,
        filename: String,
    ): Result<ExtractionFailure, List<Pair<String, Double>>> {
        var shares: Map<String, Double> = mapOf(itemId to 1.0)
        for (modifier in modifiers) {
            val next = mutableMapOf<String, Double>()
            for ((id, share) in shares) {
                when (val applied = apply(id, modifier, context, filename)) {
                    is Result.Failure -> return applied
                    is Result.Success -> applied.value.forEach { (to, part) -> next.merge(to, share * part, Double::plus) }
                }
            }
            shares = next
        }
        return Result.success(shares.toList())
    }

    /** True when [modifiers] could change what [itemId] is: the cheap test callers make first. */
    fun mayChange(itemId: String, modifiers: List<JsonObject>): Boolean =
        (itemId == BOOK || itemId in ItemVariant.BASES) && modifiers.any { typeOf(it) in VARIANT_MODIFIERS }

    private val VARIANT_MODIFIERS = setOf(
        "minecraft:set_potion", "minecraft:set_random_potion",
        "minecraft:enchant_randomly", "minecraft:enchant_with_levels", "minecraft:set_enchantments",
    )

    private fun typeOf(modifier: JsonObject): String? =
        ((modifier["function"] ?: modifier["type"]) as? JsonPrimitive)?.content

    private fun apply(
        id: String,
        modifier: JsonObject,
        context: ExtractionContext,
        filename: String,
    ): Result<ExtractionFailure, List<Pair<String, Double>>> {
        val holdsPotion = id in ItemVariant.POTION_BASES || ItemVariant.baseOf(id) in ItemVariant.POTION_BASES
        val isBook = id == BOOK || id == ItemVariant.ENCHANTED_BOOK || ItemVariant.baseOf(id) == ItemVariant.ENCHANTED_BOOK
        val unchanged: Result<ExtractionFailure, List<Pair<String, Double>>> = Result.success(listOf(id to 1.0))

        return when (typeOf(modifier)) {
            "minecraft:set_potion" -> if (!holdsPotion) unchanged else {
                val potion = (modifier["id"] as? JsonPrimitive)?.content
                    ?: return Result.failure(ExtractionFailure.JsonFailure.KeyNotFound(modifier, "id", filename))
                val base = ItemVariant.baseOrSelf(id)
                if (potion == "minecraft:empty") return Result.success(listOf(base to 1.0))
                val variant = context.variants.potionVariant(base, potion)
                    ?: return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(potion, "id", modifier, filename))
                Result.success(listOf(variant to 1.0))
            }

            "minecraft:set_random_potion" -> if (!holdsPotion) unchanged else {
                val base = ItemVariant.baseOrSelf(id)
                when (val options = options(modifier, context.potionTags, context.variants.potions, filename)) {
                    is Result.Failure -> options
                    is Result.Success -> uniform(options.value.mapNotNull { context.variants.potionVariant(base, it) }, modifier, filename)
                }
            }

            "minecraft:enchant_randomly" -> if (!isBook) unchanged else {
                val all = context.variants.enchantments.keys.let { known ->
                    if (context.version < ExtractionContextFactory.FIRST_ENCHANTMENT_TAGS) known - ItemVariantRegistry.UNDISCOVERABLE else known
                }
                when (val options = options(modifier, context.enchantmentTags, all.toList(), filename)) {
                    is Result.Failure -> options
                    is Result.Success -> randomBooks(options.value, context, modifier, filename)
                }
            }

            "minecraft:set_enchantments" -> if (!isBook) unchanged else Result.success(listOf(fixedBook(modifier, context) to 1.0))

            "minecraft:enchant_with_levels" -> if (!isBook) unchanged else Result.success(listOf(ItemVariant.ENCHANTED_BOOK to 1.0))

            else -> unchanged
        }
    }

    /** One enchantment at a constant level is a book we can name; anything else is "some enchanted book". */
    private fun fixedBook(modifier: JsonObject, context: ExtractionContext): String {
        val enchantments = modifier["enchantments"] as? JsonObject
        val single = enchantments?.entries?.singleOrNull() ?: return ItemVariant.ENCHANTED_BOOK
        val level = when (val value = single.value) {
            is JsonPrimitive -> value.doubleOrNull
            is JsonObject -> if ((value["type"] as? JsonPrimitive)?.content?.removePrefix("minecraft:") == "constant") {
                (value["value"] as? JsonPrimitive)?.doubleOrNull
            } else null
            else -> null
        }?.toInt() ?: return ItemVariant.ENCHANTED_BOOK
        return context.variants.bookVariant(single.key, level) ?: ItemVariant.ENCHANTED_BOOK
    }

    private fun randomBooks(
        enchantments: List<String>,
        context: ExtractionContext,
        modifier: JsonObject,
        filename: String,
    ): Result<ExtractionFailure, List<Pair<String, Double>>> {
        if (enchantments.isEmpty()) {
            return Result.failure(ExtractionFailure.JsonFailure.UnknownValue("no enchantments", "options", modifier, filename))
        }
        val perEnchantment = 1.0 / enchantments.size
        return Result.success(enchantments.flatMap { enchantment ->
            val maxLevel = context.variants.maxLevelOf(enchantment)
                ?: return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(enchantment, "options", modifier, filename))
            (1..maxLevel).map { level ->
                ItemVariant.enchantedBook(enchantment, level) to perEnchantment / maxLevel
            }
        })
    }

    private fun uniform(
        ids: List<String>,
        modifier: JsonObject,
        filename: String,
    ): Result<ExtractionFailure, List<Pair<String, Double>>> {
        if (ids.isEmpty()) {
            return Result.failure(ExtractionFailure.JsonFailure.UnknownValue("no variants", "options", modifier, filename))
        }
        return Result.success(ids.map { it to 1.0 / ids.size })
    }

    /**
     * A modifier's `options` (`enchantments` before 1.21): absent (every one of [all]), one id, a
     * list of ids, or a `#tag`.
     * Returned without namespace, as [ItemVariantRegistry] keys them.
     */
    private fun options(
        modifier: JsonObject,
        tags: Map<String, List<String>>,
        all: List<String>,
        filename: String,
    ): Result<ExtractionFailure, List<String>> {
        // Before 1.21, `enchant_randomly` listed them under `enchantments` (bastion's soul-speed
        // book); reading only `options` turned that into "any enchantment but soul speed".
        val ids = when (val options = modifier["options"] ?: modifier["enchantments"]) {
            null -> return Result.success(all)
            is JsonPrimitive -> listOf(options.content)
            is JsonArray -> options.mapNotNull { (it as? JsonPrimitive)?.content }
            else -> return Result.failure(ExtractionFailure.JsonFailure.UnsupportedType(options.javaClass.simpleName, "options", modifier, filename))
        }
        val resolved = ids.flatMap { option ->
            if (!option.startsWith("#")) listOf(option)
            else resolveTag(option, tags, HashSet())
                ?: return Result.failure(ExtractionFailure.JsonFailure.UnknownValue(option, "options", modifier, filename))
        }
        return Result.success(resolved.map { it.removePrefix("minecraft:") }.distinct())
    }

    /** Null when [tag] is not in [tags]; a cycle contributes nothing, as in [ExtractionContext.contentOfTag]. */
    private fun resolveTag(tag: String, tags: Map<String, List<String>>, resolving: MutableSet<String>): List<String>? {
        val members = tags[tag] ?: return null
        if (!resolving.add(tag)) return emptyList()
        return members.flatMap { member ->
            if (member.startsWith("#")) resolveTag(member, tags, resolving) ?: return null else listOf(member)
        }.also { resolving.remove(tag) }
    }

}
