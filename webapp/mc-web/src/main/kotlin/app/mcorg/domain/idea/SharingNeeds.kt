package app.mcorg.domain.idea

/**
 * Something a design needs before it can be shared with the community (MCO-640, decided in the
 * MCO-613 design round). A private design may lack any of these; saving one never fails on them.
 *
 * A name and a category are not on the list because no design can be saved without them. What it
 * makes, a description, an image and a difficulty are not on it on purpose: a design that produces
 * nothing is complete.
 *
 * [phrase] completes "Needs: …" on the Share control and in a refused save.
 */
enum class SharingNeed(val phrase: String) {
    /** Importing a design with no materials creates an empty project. */
    MATERIALS("a material list"),

    /** One the author chose. "All versions" counts when they chose it; not having chosen does not. */
    VERSION_RANGE("a version range"),

    /** A name, or "unknown" as a deliberate answer (MCO-453). */
    CREDIT("who made it"),

    /**
     * A mode that uses more of an item than it makes (MCO-452): a farm like that empties itself,
     * so the two rates are almost certainly a typo. It still saves (MCO-640's rule); the form names
     * the item under Save.
     */
    RATES("rates that use no more of an item than it makes"),
}

/** What is missing before a design with these answers can be shared, in the order the list reads. */
fun sharingNeeds(
    hasMaterials: Boolean,
    hasVersionRange: Boolean,
    hasCredit: Boolean,
    usesMoreThanItMakes: Boolean,
): List<SharingNeed> = buildList {
    if (!hasMaterials) add(SharingNeed.MATERIALS)
    if (!hasVersionRange) add(SharingNeed.VERSION_RANGE)
    if (!hasCredit) add(SharingNeed.CREDIT)
    if (usesMoreThanItMakes) add(SharingNeed.RATES)
}

/**
 * The first item, by id, that some mode uses faster than that same mode makes it, or null.
 *
 * Only within one mode, and only where both rates are measured. A farm that uses an item it does
 * not make at all is the normal case (the Nano Crop Farm eats bone meal and makes crops), and an
 * unmeasured rate is no evidence either way. Each pair is one mode's (makes, uses).
 */
fun firstItemUsedFasterThanMade(modes: List<Pair<Map<String, Int?>, Map<String, Int?>>>): String? =
    modes.flatMap { (makes, uses) ->
        uses.mapNotNull { (itemId, used) ->
            val made = makes[itemId]
            itemId.takeIf { used != null && made != null && used > made }
        }
    }.minOrNull()

/** "Needs: a material list, a version range". */
fun List<SharingNeed>.needsSentence(): String = "Needs: " + joinToString(", ") { it.phrase }
