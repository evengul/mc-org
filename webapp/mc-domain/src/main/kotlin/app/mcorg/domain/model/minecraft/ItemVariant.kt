package app.mcorg.domain.model.minecraft

/**
 * Item variants: one registry item that the game tells apart by a data component, given an id of
 * its own here (MCO-444).
 *
 * `minecraft:splash_potion` is one registry item; which potion it holds lives in its
 * `minecraft:potion_contents` component. A farm that uses Splash Potions of Oozing, or a witch farm
 * that makes Potions of Healing, has nothing to name without a variant id, so each variant is its
 * own catalog item and graph node:
 *
 * | base | variant id | keyed on |
 * |---|---|---|
 * | potion, splash_potion, lingering_potion, tipped_arrow | `minecraft:<base>/<potion>` | the potion registry id (`strong_healing`, `long_swiftness`) |
 * | enchanted_book | `minecraft:enchanted_book/<enchantment>/<level>` | the enchantment id and level |
 *
 * The potion registry id is what `set_potion`, a trade's `potion_contents` and 26.3's brewing
 * recipes all name, so every source maps onto the id without a lookup.
 *
 * The separator is `/`, as in the extractor's `minecraft:charged_creeper/<entity>`: no second
 * colon (the graph splits node keys on `:`), and an encoded `/` survives Ktor's routing as one
 * path segment. Only the bases listed here are variant bases, so `charged_creeper/…` never reads as
 * a variant. Nothing else should parse a variant id: ask this object.
 */
object ItemVariant {
    const val POTION = "minecraft:potion"
    const val SPLASH_POTION = "minecraft:splash_potion"
    const val LINGERING_POTION = "minecraft:lingering_potion"
    const val TIPPED_ARROW = "minecraft:tipped_arrow"
    const val ENCHANTED_BOOK = "minecraft:enchanted_book"

    /** The bases whose variant is a potion, in the order the catalog lists them. */
    val POTION_BASES = listOf(POTION, SPLASH_POTION, LINGERING_POTION, TIPPED_ARROW)

    val BASES: Set<String> = (POTION_BASES + ENCHANTED_BOOK).toSet()

    /** The base item a variant id belongs to, or null when [id] is not a variant. */
    fun baseOf(id: String): String? {
        val slash = id.indexOf('/')
        if (slash < 0) return null
        return id.substring(0, slash).takeIf { it in BASES }
    }

    fun isVariant(id: String): Boolean = baseOf(id) != null

    /** [id] itself when it is not a variant. */
    fun baseOrSelf(id: String): String = baseOf(id) ?: id

    /** `minecraft:splash_potion` + `minecraft:oozing` -> `minecraft:splash_potion/oozing`. */
    fun potion(base: String, potionId: String): String {
        require(base in POTION_BASES) { "$base does not hold a potion" }
        return "$base/${potionId.removePrefix("minecraft:")}"
    }

    /** `minecraft:sharpness`, 5 -> `minecraft:enchanted_book/sharpness/5`. */
    fun enchantedBook(enchantmentId: String, level: Int): String {
        require(level >= 1) { "enchantment level $level is below 1" }
        return "$ENCHANTED_BOOK/${enchantmentId.removePrefix("minecraft:")}/$level"
    }
}
