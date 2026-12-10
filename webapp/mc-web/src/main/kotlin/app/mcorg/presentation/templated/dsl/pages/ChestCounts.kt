package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.pipeline.resources.CarriedBoxes
import app.mcorg.pipeline.resources.FollowedChests
import app.mcorg.pipeline.resources.MeasuredStock
import kotlinx.html.*

/**
 * What the chests say, when it differs from what someone typed (MCO-539).
 *
 * Rendered **only** on disagreement, and only where there are tagged containers at all. A project
 * mid-tagging would otherwise grow a column of `-everything` chips saying nothing except that the
 * work is not finished, which is both noise and a lie about the data.
 *
 * The delta is signed because the direction is the whole message, and negative is the *expected*
 * state rather than an error: it means storage exists that has not been tagged yet. Positive means
 * there is more than anyone thought.
 *
 * The sign is never the only signal — the number and the word both carry it — because colour alone
 * fails a colour-blind reader. See docs-product.
 */
fun FlowContent.driftChip(
    worldId: Int,
    projectId: Int,
    /** The element the adopt response replaces: the row this chip sits in, as the adopt renders it. */
    rowId: String,
    resourceId: Int,
    itemName: String,
    current: Int,
    measured: MeasuredStock?,
) {
    if (measured == null || measured.containerCount == 0) return
    val delta = measured.measured - current
    if (delta == 0L) return

    span("resource-row__drift ${if (delta < 0) "resource-row__drift--under" else "resource-row__drift--over"}") {
        attributes["title"] = driftTitle(measured)
        +"${measured.measured} in ${measured.containerCount} ${if (measured.containerCount == 1) "chest" else "chests"}"
        span("resource-row__drift-delta") { +(if (delta > 0) "+$delta" else "$delta") }
    }
    ghostButton(small = true, classes = "resource-row__adopt") {
        attributes["hx-post"] =
            "/worlds/$worldId/projects/$projectId/resources/gathering/$resourceId/adopt"
        attributes["hx-target"] = "#$rowId"
        attributes["hx-swap"] = "outerHTML"
        attributes["aria-label"] = "Set $itemName to ${measured.measured}, what the chests hold"
        // Not "Adopt". That is the issue's word for the mechanism, and it tells a player nothing
        // about what pressing it does — the label names the outcome instead.
        +"Set to ${measured.measured}"
    }
}

/**
 * Where a storage-tracked count comes from, in place of the counters it no longer has (MCO-540).
 *
 * Says *why* the number cannot be typed, not only that it cannot: the title names the setting that
 * made it so, which is the way back to typing it. An item in no chest says so rather than leaving
 * a bare zero to look like a bug.
 */
fun FlowContent.followedLabel(measured: MeasuredStock?, followed: FollowedChests) {
    span("followed-count") {
        attributes["title"] = FOLLOWED_TITLE
        +followedText(measured, followed)
    }
}

internal const val FOLLOWED_TITLE =
    "Counted from tagged chests. This project's counts follow its chests, so they can't be typed. " +
        "Change it under the project's Settings → Chest counts."

/** "from 4 chests · 2m ago", or "in none of 4 chests" for an item the chests do not hold. */
internal fun followedText(measured: MeasuredStock?, followed: FollowedChests): String =
    if (measured != null && measured.containerCount > 0) {
        "from ${chestCount(measured.containerCount)}" + (measured.oldestSeenAt?.let { " · ${it.formatAsRelative()}" } ?: "")
    } else {
        "in none of ${chestCount(followed.containerCount)}"
    }

private fun chestCount(count: Int) = if (count == 1) "1 chest" else "$count chests"

/**
 * "Even is carrying 2 tagged shulker boxes; Alex 1. 1 tagged shulker box is in Sam's ender chest.
 * What is in them still counts."
 *
 * Boxes in an ender chest get their own sentence (MCO-628): they are not on the player, and whoever
 * is looking for the stock needs to know the player has to go and fetch it. A carrier with no name
 * is one who deleted their account (V2_81_0): "Someone is carrying …", "… in someone's ender chest".
 */
internal fun carriedText(carried: List<CarriedBoxes>): String {
    fun boxes(n: Int) = if (n == 1) "1 tagged shulker box" else "$n tagged shulker boxes"
    val (stored, onPlayers) = carried.partition { it.inEnderChest }
    val sentences = mutableListOf<String>()
    onPlayers.firstOrNull()?.let { first ->
        val rest = onPlayers.drop(1).joinToString("") { "; ${it.playerName ?: "someone"} ${it.boxes}" }
        sentences += "${first.playerName ?: "Someone"} is carrying ${boxes(first.boxes)}$rest."
    }
    stored.firstOrNull()?.let { first ->
        val verb = if (first.boxes == 1) "is" else "are"
        val rest = stored.drop(1).joinToString("") { "; ${it.boxes} in ${it.playerName ?: "someone"}'s" }
        sentences += "${boxes(first.boxes)} $verb in ${first.playerName ?: "someone"}'s ender chest$rest."
    }
    val them = if (carried.sumOf { it.boxes } == 1) "it" else "them"
    return sentences.joinToString(" ") + " What is in $them still counts."
}


/**
 * How much to trust the number, which is the question a drift chip provokes.
 *
 * The age is of the *oldest* contributing reading: one chest nobody has walked past in a week is
 * what makes a total stale, and an average would hide exactly that.
 */
private fun driftTitle(measured: MeasuredStock): String {
    val seen = measured.oldestSeenAt ?: return "Measured in ${measured.containerCount} tagged container(s)."
    return "Measured in ${measured.containerCount} tagged container(s). " +
        "Oldest reading ${seen.formatAsRelative()}. A container nobody has been near is not re-read."
}
