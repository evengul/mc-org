package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.Author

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
     * A link to the post it came from (MCO-455), unless it is credited "I did": every design taken
     * from somewhere else can be traced back to it, and corrected from it later.
     */
    SOURCE("a link to where it came from"),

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
    hasSource: Boolean,
    /** Credited "I did": its creator is the first name on the credit, and needs no source. */
    creditedToCreator: Boolean,
    usesMoreThanItMakes: Boolean,
): List<SharingNeed> = buildList {
    if (!hasMaterials) add(SharingNeed.MATERIALS)
    if (!hasVersionRange) add(SharingNeed.VERSION_RANGE)
    if (!hasCredit) add(SharingNeed.CREDIT)
    if (!hasSource && !creditedToCreator) add(SharingNeed.SOURCE)
    if (usesMoreThanItMakes) add(SharingNeed.RATES)
}

/**
 * Whether this credit is "I did" for the player named [creatorName]: their name comes first, which
 * is how the form reads a stored credit back as "I did" (`creditAnswerFor`).
 */
fun Author?.creditsFirst(creatorName: String?): Boolean = creatorName != null && when (this) {
    is Author.SingleAuthor -> name == creatorName
    is Author.Team -> members.minByOrNull { it.order }?.name == creatorName
    is Author.TeamAuthor -> name == creatorName
    Author.Unknown, null -> false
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
