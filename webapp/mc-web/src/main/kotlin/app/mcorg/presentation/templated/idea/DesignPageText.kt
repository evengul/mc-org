package app.mcorg.presentation.templated.idea

import app.mcorg.domain.idea.ITEMS_CHECKED_FROM
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.noteOrNull
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan

/** "1.21" for 1.21.0: a player calls the release by its name, not its zero patch. */
internal fun MinecraftVersion.short(): String = when (this) {
    is MinecraftVersion.Release -> if (patch == 0) "$major.$minor" else "$major.$minor.$patch"
    else -> toString()
}

/**
 * The facts row "Works in", one line per range as stored (MCO-454): "1.21 and later", then
 * "1.13 to 1.20.6, with changes", which the page draws muted. "All versions", or "Not chosen yet"
 * (MCO-640), which Sharing then asks for. Import treats an unchosen range as no limit.
 */
internal data class WorksInLine(val text: String, val withChanges: Boolean = false)

internal fun worksInLines(versions: DesignVersions?): List<WorksInLine> = when (versions) {
    null -> listOf(WorksInLine("Not chosen yet"))
    DesignVersions.All -> listOf(WorksInLine("All versions"))
    is DesignVersions.Some -> versions.ranges.map { span ->
        WorksInLine(if (span.withChanges) "${span.words()}, with changes" else span.words(), span.withChanges)
    }
}

/** [worksInLines] as one phrase, for a sentence that names them. */
internal fun worksInText(versions: DesignVersions?): String = worksInLines(versions).joinToString("; ") { it.text }

private fun VersionSpan.words(): String {
    val from = from
    val to = to
    return when {
        from != null && to != null -> if (from == to) from.short() else "${from.short()} to ${to.short()}"
        from != null -> "${from.short()} and later"
        to != null -> "${to.short()} and earlier"
        else -> "All versions"
    }
}

/** "on 1.21 or later": the words after "Worlds you run, ". */
private fun VersionSpan.onWords(): String {
    val from = from
    val to = to
    return when {
        from != null && to != null -> if (from == to) "on ${from.short()}" else "on ${from.short()} to ${to.short()}"
        from != null -> "on ${from.short()} or later"
        to != null -> "on ${to.short()} or earlier"
        else -> ""
    }
}

/**
 * The hint under the world select: which worlds the list holds, and what a "with changes" mark on
 * one of them means. "Lists the worlds you run on 1.21 or later. A world marked “with changes”
 * needs the changes described above." It points at the mark rather than naming versions a second
 * time, since the list already says which world needs changes. Versions no world can be on are
 * left out of it.
 */
internal fun importHintText(versions: DesignVersions?, limitedToShares: Boolean = false): String {
    // A design shared with a world, read by someone else, goes only into those worlds (MCO-774).
    val worlds = if (limitedToShares) "Lists the worlds you run that it is shared with" else "Lists the worlds you run"
    if (versions !is DesignVersions.Some || versions.ranges.isEmpty()) return "$worlds."

    // No world can be on a version before ITEMS_CHECKED_FROM, since none is ingested: a From below
    // it excludes nothing, and a range that ends before it holds no world at all.
    val reachable = versions.ranges
        .filter { span -> span.to.let { it == null || it >= ITEMS_CHECKED_FROM } }
        .map { span -> span.from.let { if (it != null && it < ITEMS_CHECKED_FROM) span.copy(from = null) else span } }
    val spans = mergeTouching(reachable)
    val listed = if (spans.isEmpty() || spans.any { it.from == null && it.to == null }) "$worlds."
        else "$worlds${if (limitedToShares) ", " else " "}${spans.joinToString(", or ") { it.onWords() }}."
    // Only a range some world can be in puts the mark on the list.
    if (reachable.none { it.withChanges }) return listed

    // "Described above" only when the note is there to be above; a private design may lack it.
    val needs = if (versions.noteOrNull() != null) "the changes described above" else "changes to work"
    return "$listed A world marked “with changes” needs $needs."
}

/**
 * The ranges as the fewest spans that cover them: overlapping ranges, and ranges that follow on
 * from one another, are one span. "Follow on" is read from the numbers alone, since the list of
 * releases is not to hand: 1.21.4 then 1.21.5, 1.20.6 then 1.21, or 1.21.11 then 26.1. So a range
 * that stops short of its line's last patch (1.13 to 1.20.4, then 1.21) reads as one span here and
 * hides that gap. This is the hint only: the world list beside it uses [DesignVersions.fit].
 */
private fun mergeTouching(ranges: List<VersionSpan>): List<VersionSpan> {
    val sorted = ranges.sortedWith(compareBy(nullsFirst(DesignVersions.versionOrder)) { it.from })
    val merged = mutableListOf<VersionSpan>()
    sorted.forEach { span ->
        val last = merged.lastOrNull()
        if (last != null && (last.overlaps(span) || followsOn(last.to, span.from))) {
            val lastTo = last.to
            val spanTo = span.to
            val to = if (lastTo == null || spanTo == null) null else maxOf(lastTo, spanTo, DesignVersions.versionOrder)
            merged[merged.lastIndex] = VersionSpan(from = last.from, to = to)
        } else {
            merged += VersionSpan(from = span.from, to = span.to)
        }
    }
    return merged
}

private fun followsOn(end: MinecraftVersion?, start: MinecraftVersion?): Boolean {
    if (end !is MinecraftVersion.Release || start !is MinecraftVersion.Release) return false
    // 1.21.11 then 26.1: a new major line's first release follows the last of the old one.
    if (start.major > end.major) return start.minor <= 1 && start.patch == 0
    if (end.major != start.major) return false
    return (start.minor == end.minor && start.patch == end.patch + 1) ||
        (start.minor == end.minor + 1 && start.patch == 0)
}

/** "TNT", "Blocks", "TNT and blocks", or null when it dupes nothing (MCO-484, D1). */
internal fun dupesText(tnt: Boolean, blocks: Boolean): String? = when {
    tnt && blocks -> "TNT and blocks"
    tnt -> "TNT"
    blocks -> "Blocks"
    else -> null
}

/** What follows "This design dupes": "TNT", "blocks", "TNT and blocks" (MCO-484, R4). */
internal fun dupesPhrase(tnt: Boolean, blocks: Boolean): String? = when {
    tnt && blocks -> "TNT and blocks"
    tnt -> "TNT"
    blocks -> "blocks"
    else -> null
}

private fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

/**
 * Delete design's sentence (MCO-730): what goes with it, and that imported projects stay. A count
 * of zero is left out. Projects are copies, so deleting the design never touches them
 * (`projects.project_idea_id` is `ON DELETE SET NULL`).
 */
internal fun designDeletionSentence(materials: Int, outputs: Int, importedProjects: Int): String {
    val parts = buildList {
        if (materials > 0) add(count(materials, "material"))
        if (outputs > 0) add(count(outputs, "output"))
    }
    val singular = parts.size == 1 && (materials == 1 || outputs == 1)
    val goes = when {
        parts.isEmpty() -> "Nothing else goes with it."
        else -> "Its ${parts.joinToString(" and ")} ${if (singular) "goes" else "go"} with it."
    }
    val stays = when {
        importedProjects <= 0 -> null
        importedProjects == 1 -> "The 1 project imported from it stays in its world."
        else -> "The $importedProjects projects imported from it stay in their worlds."
    }
    return listOfNotNull(goes, stays).joinToString(" ")
}

/**
 * "Before it can be shared, it needs a material list and a version range." MCO-640's list, said
 * in words (MCO-743 frame 4), with no ✓ or ✕.
 */
internal fun sharingNeedsSentence(needs: List<SharingNeed>): String {
    val phrases = needs.map { it.phrase }
    val list = when (phrases.size) {
        1 -> phrases[0]
        else -> phrases.dropLast(1).joinToString(", ") + " and " + phrases.last()
    }
    return "Before it can be shared, it needs $list."
}
