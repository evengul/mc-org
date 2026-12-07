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
}

/** What is missing before a design with these answers can be shared, in the order the list reads. */
fun sharingNeeds(
    hasMaterials: Boolean,
    hasVersionRange: Boolean,
    hasCredit: Boolean,
): List<SharingNeed> = buildList {
    if (!hasMaterials) add(SharingNeed.MATERIALS)
    if (!hasVersionRange) add(SharingNeed.VERSION_RANGE)
    if (!hasCredit) add(SharingNeed.CREDIT)
}

/** "Needs: a material list, a version range". */
fun List<SharingNeed>.needsSentence(): String = "Needs: " + joinToString(", ") { it.phrase }
