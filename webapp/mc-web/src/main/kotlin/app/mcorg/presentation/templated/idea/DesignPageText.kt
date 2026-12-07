package app.mcorg.presentation.templated.idea

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange

/** "1.21" for 1.21.0: a player calls the release by its name, not its zero patch. */
internal fun MinecraftVersion.short(): String = when (this) {
    is MinecraftVersion.Release -> if (patch == 0) "$major.$minor" else "$major.$minor.$patch"
    else -> toString()
}

/**
 * The facts row "Works in": "1.21 and later", "1.20 to 1.21.4", "All versions", or "Not chosen
 * yet" (MCO-640), which Sharing then asks for. Import treats an unchosen range as no limit.
 */
internal fun worksInText(range: MinecraftVersionRange?): String = when (range) {
    null -> "Not chosen yet"
    is MinecraftVersionRange.Unbounded -> "All versions"
    is MinecraftVersionRange.LowerBounded -> "${range.from.short()} and later"
    is MinecraftVersionRange.UpperBounded -> "${range.to.short()} and earlier"
    is MinecraftVersionRange.Bounded ->
        if (range.from == range.to) range.from.short() else "${range.from.short()} to ${range.to.short()}"
}

/** The hint under the world select: which worlds it lists, and why. */
internal fun importHintText(range: MinecraftVersionRange?, limitedToShares: Boolean = false): String {
    // A design shared with a world, read by someone else, goes only into those worlds (MCO-774).
    val worlds = if (limitedToShares) "Worlds it is shared with that you run" else "Worlds you run"
    return when (range) {
        null, is MinecraftVersionRange.Unbounded -> "$worlds."
        is MinecraftVersionRange.LowerBounded -> "$worlds, on ${range.from.short()} or later."
        is MinecraftVersionRange.UpperBounded -> "$worlds, on ${range.to.short()} or earlier."
        is MinecraftVersionRange.Bounded ->
            if (range.from == range.to) "$worlds, on ${range.from.short()}."
            else "$worlds, on ${range.from.short()} to ${range.to.short()}."
    }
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
