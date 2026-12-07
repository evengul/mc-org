package app.mcorg.presentation.templated.dsl.pages

import java.util.Locale

/** One mode's use of one item, before rows are grouped. [mode] is null on a farm without modes. */
internal data class ModeUse(val itemId: String, val mode: String?, val ratePerHour: Int?)

/** One row of a Uses table: an item, the modes it stands for (null without modes), and a rate. */
internal data class UseRow(val itemId: String, val modes: String?, val ratePerHour: Int?)

/**
 * The rows of a Uses table (MCO-452, boards U2–U4), shared by the design page and the built page.
 *
 * Modes that use an item at the same rate are one row, so a farm whose seven modes all eat bone
 * meal says so once: "All 7 modes". Where the rates differ, each rate is its own row, and the
 * largest group of an item every mode uses is "6 other modes" beside the one that differs. Any
 * other group names its modes, as the import review's Makes does (MCO-646, I1).
 *
 * [allModes] is every mode the farm has, in its order; with fewer than two there is no mode
 * column, and [UseRow.modes] is null.
 *
 * Ordered by item, then the named rows before the "other modes" one, then the higher rate first.
 */
internal fun useRows(uses: List<ModeUse>, allModes: List<String>): List<UseRow> {
    if (allModes.size < 2) {
        return uses.distinctBy { it.itemId }
            .map { UseRow(it.itemId, null, it.ratePerHour) }
            .sortedBy { it.itemId }
    }
    val order = allModes.withIndex().associate { (i, name) -> name to i }
    return uses.groupBy { it.itemId }.toSortedMap().flatMap { (itemId, byItem) ->
        val groups = byItem.groupBy { it.ratePerHour }
            .map { (rate, members) -> rate to members.mapNotNull { it.mode }.distinct().sortedBy { order[it] ?: Int.MAX_VALUE } }
        val everyMode = byItem.mapNotNull { it.mode }.toSet().size == allModes.size
        val largest = groups.maxByOrNull { it.second.size }
        groups.map { group ->
            val (rate, modes) = group
            val rest = everyMode && groups.size > 1 && group === largest && modes.size > 2
            val label = when {
                modes.size == allModes.size -> "All ${allModes.size} modes"
                rest -> "${modes.size} other modes"
                else -> modes.joinToString(", ")
            }
            Triple(UseRow(itemId, label, rate), rest, rate)
        }.sortedWith(compareBy<Triple<UseRow, Boolean, Int?>> { it.second }.thenByDescending { it.third ?: -1 })
            .map { it.first }
    }
}

/** "2,400 / hour", or "not measured": a blank rate is never shown as 0 (MCO-452). */
internal fun useRateText(ratePerHour: Int?): String? =
    ratePerHour?.let { "${"%,d".format(Locale.ROOT, it)} / hour" }

/** U3's sentence, so nobody reads Uses as planned. */
internal const val USES_NOT_PLANNED = "Keep it stocked yourself. Seam doesn't add what a farm uses to any plan."
