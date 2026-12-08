package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion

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

    /**
     * A name for each way, once there is more than one (MCO-804). An unnamed way is saved as
     * "Way 2" ([unnamedWayName]), which says nothing to someone choosing between them. Next to
     * Materials, since a way to build it is one of its lists.
     */
    WAY_NAMES("a name for each way"),

    /** One the author chose. "All versions" counts when they chose it; not having chosen does not. */
    VERSION_RANGE("a version range"),

    /** Ranges that overlap say two things about one version (MCO-454). A gap is two ranges that don't. */
    VERSION_OVERLAP("version ranges that don't overlap"),

    /** A range "with changes" says the changes are in the note, so the note must say them (MCO-454). */
    VERSION_NOTE("a note on what changes between versions"),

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
    versions: DesignVersions?,
    hasCredit: Boolean,
    hasSource: Boolean,
    /** Credited "I did": its creator is the first name on the credit, and needs no source. */
    creditedToCreator: Boolean,
    usesMoreThanItMakes: Boolean,
    /** More than one way, and one of them is unnamed: saved as [unnamedWayName]. */
    unnamedWays: Boolean,
): List<SharingNeed> = buildList {
    if (!hasMaterials) add(SharingNeed.MATERIALS)
    if (unnamedWays) add(SharingNeed.WAY_NAMES)
    if (versions == null) add(SharingNeed.VERSION_RANGE)
    if (versions?.firstOverlap() != null) add(SharingNeed.VERSION_OVERLAP)
    if (versions != null && versions.hasWithChanges && versions.noteOrNull() == null) add(SharingNeed.VERSION_NOTE)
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

/**
 * What a way left unnamed is saved as once a design has more than one (MCO-804, board WA4): "Way 2",
 * by where it stands among them. The form reads it back as unnamed ([isUnnamedWayName]), so it says
 * "Way 2, not named yet" again rather than presenting the stand-in as a name someone chose.
 */
fun unnamedWayName(number: Int): String = "Way $number"

/**
 * Whether a stored way's name is [unnamedWayName]'s stand-in. Only meaningful on a design with more
 * than one way: a lone way is never asked for a name. `GetIdeaSharingNeedsStep` asks the same
 * question in SQL, with the same pattern.
 */
fun isUnnamedWayName(name: String): Boolean = UNNAMED_WAY.matches(name.trim())

private val UNNAMED_WAY = Regex("Way [1-9][0-9]*")

/** "Needs: a material list, a version range". */
fun List<SharingNeed>.needsSentence(): String = "Needs: " + joinToString(", ") { it.phrase }

/**
 * The first two ranges that overlap, the one that starts later second, or null. "1.21.3 to the
 * latest starts inside 1.17 to 1.21.4."
 */
fun DesignVersions.firstOverlap(): Pair<VersionSpan, VersionSpan>? {
    if (this !is DesignVersions.Some) return null
    val sorted = ranges.sortedWith(compareBy<VersionSpan, MinecraftVersion?>(nullsFirst(DesignVersions.versionOrder)) { it.from })
    for (i in sorted.indices) for (j in i + 1 until sorted.size) {
        if (sorted[i].overlaps(sorted[j])) return sorted[i] to sorted[j]
    }
    return null
}

/** Whether any range works only with changes, which the note then has to say. */
val DesignVersions.hasWithChanges: Boolean
    get() = this is DesignVersions.Some && ranges.any { it.withChanges }

/** The note, when there is one worth showing. */
fun DesignVersions.noteOrNull(): String? = (this as? DesignVersions.Some)?.note?.trim()?.takeIf { it.isNotEmpty() }
