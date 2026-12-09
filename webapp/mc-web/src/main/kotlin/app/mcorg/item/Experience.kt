package app.mcorg.item

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Experience as something a design makes (MCO-834): an output in points per hour, beside the items.
 *
 * ## Why a constant here and not a row in `minecraft_items`
 *
 * Every item catalog in the web layer is `minecraft_items WHERE is_item IS NOT FALSE`, and the same
 * catalog serves every search: Materials, a way's Makes and Uses, the project page, the resource
 * panel's "replace item". A synthetic row only has two settings, and neither works. With `is_item`
 * false, as water and lava have, it is invisible to the picker and the validator, which would then
 * need this special case anyway. With it true, Experience becomes a material a project can be asked
 * to gather, and the planner has no source for it. A row would also go through ingestion, an
 * `ExtractionVersion` bump and the graph builder, which reads `minecraft_items` too.
 *
 * So Experience is offered only where a design says what it makes, and is known by this id
 * everywhere it is read back. Nothing in a world demands experience yet, so it is not carried into a
 * world when a design is imported (`ValidateItemIdsStep`); the planner never sees the id.
 *
 * ## Why `seam:` and not `minecraft:`
 *
 * It is not a game id, and the namespace says so. `minecraft:experience` would sit next to the real
 * `minecraft:experience_bottle` and could one day collide with an id Mojang adds; `seam:experience`
 * cannot, and no catalog lookup can ever find it by accident.
 */
object Experience {
    const val ID = "seam:experience"
    const val NAME = "Experience"

    /** Points, not levels: a level costs more the higher it is, so levels per hour is no fixed rate. */
    const val RATE_LABEL = "Points per hour"

    /** Points from level 0 to 30, the enchanting table's top offer. */
    const val POINTS_TO_LEVEL_30 = 1395

    fun isExperience(itemId: String): Boolean = itemId == ID

    /**
     * Whether a typed search should offer it: a prefix of the name ("exp" included), or "xp",
     * which players say as often as "experience".
     */
    fun matchesSearch(query: String): Boolean {
        val q = query.trim().lowercase()
        // Two letters at least: one "e" would put it on top of every search for emerald or egg.
        if (q.length < 2) return false
        return NAME.lowercase().startsWith(q) || q == "xp"
    }

    /** "12,000 points / hour". */
    fun rateText(pointsPerHour: Int): String = "${"%,d".format(Locale.ROOT, pointsPerHour)} points / hour"

    /**
     * "0 → 30 every 7 min": the rate as a level a player recognises. Null for no rate. Rounded to a
     * minute below two hours and to an hour above, since the rate it comes from is an estimate.
     */
    fun levelEquivalent(pointsPerHour: Int): String? {
        if (pointsPerHour <= 0) return null
        val minutes = POINTS_TO_LEVEL_30 * 60.0 / pointsPerHour
        return when {
            minutes < 1 -> "0 → 30 in under a minute"
            minutes < 120 -> "0 → 30 every ${minutes.roundToInt()} min"
            else -> "0 → 30 every ${(minutes / 60).roundToInt()} hours"
        }
    }
}
