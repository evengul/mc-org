package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.failure.ExtractionFailure
import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.Result

/**
 * Which item variants ([ItemVariant]) one version has, and what they are called (MCO-444).
 *
 * Self-versioning the way [ExtractionContextFactory.registryIds] is: a potion or enchantment is in
 * the version when the version's lang file names it. Two fixed tables supply what the lang file
 * cannot: which `long_`/`strong_` forms a potion has (they share their base's lang key), and each
 * enchantment's maximum level (lang has only the name). Both are checked rather than trusted:
 *
 * - a lang name with no entry here fails the version ([unknownLangNames]), so a potion or
 *   enchantment Mojang adds is noticed instead of silently missing from the catalog;
 * - at ingestion, the potion list is compared with the data generator's own potion registry
 *   (`ExtractMinecraftDataStep`). The E2E tests' cached extractions have no reports, which is why
 *   the list is built from lang here rather than read from the registry.
 *
 * The enchantment levels were read from `data/minecraft/enchantment/<id>.json` (`max_level`) in
 * 1.21.11's server jar. No vanilla enchantment's maximum has changed since 1.18.
 *
 * @property potions potion registry ids without namespace (`strong_healing`), in table order.
 * @property enchantments enchantment id without namespace -> maximum level.
 */
data class ItemVariantRegistry(
    val potions: List<String>,
    val enchantments: Map<String, Int>,
    val names: Map<String, String>,
) {
    val ids: Set<String> get() = names.keys

    fun hasPotion(potionId: String): Boolean = potionId.removePrefix("minecraft:") in potions

    fun maxLevelOf(enchantmentId: String): Int? = enchantments[enchantmentId.removePrefix("minecraft:")]

    /** The variant of [base] holding [potionId], or null when this version has no such variant. */
    fun potionVariant(base: String, potionId: String): String? =
        ItemVariant.potion(base, potionId).takeIf { it in names }

    fun bookVariant(enchantmentId: String, level: Int): String? =
        ItemVariant.enchantedBook(enchantmentId, level).takeIf { it in names }

    companion object {
        val EMPTY = ItemVariantRegistry(emptyList(), emptyMap(), emptyMap())

        /** Every potion in the potion registry from 1.18 to 26.4, minus `empty`. */
        internal val POTIONS = listOf(
            "water", "mundane", "thick", "awkward",
            "night_vision", "long_night_vision",
            "invisibility", "long_invisibility",
            "leaping", "long_leaping", "strong_leaping",
            "fire_resistance", "long_fire_resistance",
            "swiftness", "long_swiftness", "strong_swiftness",
            "slowness", "long_slowness", "strong_slowness",
            "turtle_master", "long_turtle_master", "strong_turtle_master",
            "water_breathing", "long_water_breathing",
            "healing", "strong_healing",
            "harming", "strong_harming",
            "poison", "long_poison", "strong_poison",
            "regeneration", "long_regeneration", "strong_regeneration",
            "strength", "long_strength", "strong_strength",
            "weakness", "long_weakness",
            "luck",
            "slow_falling", "long_slow_falling",
            "wind_charged", "weaving", "oozing", "infested",
            "freezing", "long_freezing",
        )

        /** Lang effect names with no potion of their own: the uncraftable potion, and levitation. */
        private val LANG_ONLY_EFFECTS = setOf("empty", "levitation")

        /** Named plain "Tipped Arrow" by the game, and made by nobody. */
        private val UNNAMED_TIPPED_ARROWS = setOf("mundane", "thick", "awkward")

        internal val ENCHANTMENT_MAX_LEVEL = mapOf(
            "aqua_affinity" to 1, "bane_of_arthropods" to 5, "binding_curse" to 1, "blast_protection" to 4,
            "breach" to 4, "channeling" to 1, "density" to 5, "depth_strider" to 3, "efficiency" to 5,
            "feather_falling" to 4, "fire_aspect" to 2, "fire_protection" to 4, "flame" to 1, "fortune" to 3,
            "frost_walker" to 2, "impaling" to 5, "infinity" to 1, "knockback" to 2, "looting" to 3,
            "loyalty" to 3, "luck_of_the_sea" to 3, "lunge" to 3, "lure" to 3, "mending" to 1,
            "multishot" to 1, "piercing" to 4, "power" to 5, "projectile_protection" to 4, "protection" to 4,
            "punch" to 2, "quick_charge" to 3, "respiration" to 3, "riptide" to 3, "sharpness" to 5,
            "silk_touch" to 1, "smite" to 5, "soul_speed" to 3, "sweeping_edge" to 3, "swift_sneak" to 3,
            "thorns" to 3, "unbreaking" to 3, "vanishing_curse" to 1, "wind_burst" to 3,
            // The id before 1.20.5 renamed it; dropped wherever `sweeping_edge` exists, since the
            // lang file keeps the old key beside the new one.
            "sweeping" to 3,
        )

        /**
         * Enchantments `enchant_randomly` never picks when the loot table names no options, before
         * 1.21 made the options explicit: the game filtered on `isDiscoverable`, which only these
         * two fail.
         */
        val UNDISCOVERABLE = setOf("soul_speed", "swift_sneak")

        private const val EFFECT = ".effect."
        private const val ENCHANTMENT = "enchantment.minecraft."
        private const val ITEM_SUFFIX = " (Item)"

        fun from(version: MinecraftVersion.Release, lang: Map<String, String>): Result<ExtractionFailure, ItemVariantRegistry> {
            val unknown = unknownLangNames(lang)
            if (unknown.isNotEmpty()) {
                return Result.failure(ExtractionFailure.UnknownItemVariants(version, unknown))
            }

            val potions = POTIONS.filter { "item.minecraft.potion$EFFECT${effectName(it)}" in lang }
            val enchantments = ENCHANTMENT_MAX_LEVEL
                .filterKeys { "$ENCHANTMENT$it" in lang }
                .let { present -> if ("sweeping_edge" in present) present - "sweeping" else present }

            val names = buildMap {
                for (base in ItemVariant.POTION_BASES) {
                    val local = base.removePrefix("minecraft:")
                    for (potion in potions) {
                        if (base == ItemVariant.TIPPED_ARROW && potion in UNNAMED_TIPPED_ARROWS) continue
                        val effectName = lang["item.minecraft.$local$EFFECT${effectName(potion)}"] ?: continue
                        put(ItemVariant.potion(base, potion), potionName(effectName, potion, lang) + ITEM_SUFFIX)
                    }
                }
                val book = lang["item.minecraft.enchanted_book"] ?: "Enchanted Book"
                for ((enchantment, maxLevel) in enchantments) {
                    val enchantmentName = lang.getValue("$ENCHANTMENT$enchantment")
                    for (level in 1..maxLevel) {
                        val levelName = if (maxLevel == 1) "" else " " + (lang["enchantment.level.$level"] ?: level.toString())
                        put(ItemVariant.enchantedBook(enchantment, level), "$book ($enchantmentName$levelName)$ITEM_SUFFIX")
                    }
                }
            }

            return Result.success(ItemVariantRegistry(potions, enchantments, names))
        }

        /**
         * Fails when the lang-derived potion list and the data generator's potion registry disagree,
         * `empty` aside. The lang check catches a new effect name; this one catches a new `long_`
         * or `strong_` form of an old one, which brings no lang key with it.
         */
        fun checkPotions(
            version: MinecraftVersion.Release,
            variants: ItemVariantRegistry,
            registryPotions: Set<String>,
        ): Result<ExtractionFailure, Unit> {
            val registry = registryPotions - "empty"
            val missing = (registry - variants.potions.toSet()).sorted()
            val extra = (variants.potions.toSet() - registry).sorted()
            return if (missing.isEmpty() && extra.isEmpty()) Result.success(Unit)
            else Result.failure(ExtractionFailure.PotionRegistryMismatch(version, missing, extra))
        }

        /** `strong_healing` -> `healing`: how the game names a potion, and the key its lang entry has. */
        internal fun effectName(potion: String): String = potion.removePrefix("long_").removePrefix("strong_")

        /**
         * "Potion of Healing" -> "Potion of Healing II" for `strong_`, "… (Long)" for `long_`. The
         * game shows the level the same way (`potion.potency.1`); a long potion's only mark in game
         * is its duration, which has no lang word, so "Long" is ours.
         */
        private fun potionName(effectName: String, potion: String, lang: Map<String, String>): String = when {
            potion.startsWith("strong_") -> "$effectName ${lang["potion.potency.1"] ?: "II"}"
            potion.startsWith("long_") -> "$effectName (Long)"
            else -> effectName
        }

        /** Lang potion effects and enchantments the tables above do not know. */
        internal fun unknownLangNames(lang: Map<String, String>): List<String> {
            val knownEffects = POTIONS.map(::effectName).toSet() + LANG_ONLY_EFFECTS
            val effects = lang.keys
                .filter { it.startsWith("item.minecraft.potion$EFFECT") }
                .map { it.substringAfter(EFFECT) }
                .filter { it !in knownEffects }
            val enchantments = lang.keys
                .filter { it.startsWith(ENCHANTMENT) && !it.removePrefix(ENCHANTMENT).contains('.') }
                .map { it.removePrefix(ENCHANTMENT) }
                .filter { it !in ENCHANTMENT_MAX_LEVEL }
            return (effects.map { "potion effect $it" } + enchantments.map { "enchantment $it" }).sorted()
        }
    }
}
