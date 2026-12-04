package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.pipeline.resources.ItemAsk
import app.mcorg.pipeline.resources.ModeAsk
import app.mcorg.pipeline.resources.PlanAsk
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.itemKind
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.presentation.templated.dsl.sectionHeading
import java.util.Locale
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.summary

/**
 * FEEDS: what the world's plans ask of a built farm (MCO-605, rewritten by MCO-738 from the old
 * "Set it to" box).
 *
 * It says how long to run the farm and which item sets that, then one row per item: how much is
 * asked for, how long that takes, and the plans that ask, as links. What nothing asks for is one
 * line under the rows. Rates read "N / hour".
 *
 * A farm without modes is one run, so it gets one headline; with modes, one headline per mode that
 * takes real time, longest first, and the modes that take seconds on one line.
 *
 * On a phone the rows are cards and only the first three show, with a count of the rest. Both
 * shapes are in the markup and the stylesheet shows one (`feeds__wide`, `feeds__narrow`).
 *
 * @param asks what the plans ask; null or empty when nothing does.
 * @param made every item the farm makes, so the line for what nothing asks for can name them.
 */
internal fun FlowContent.farmFeeds(worldId: Int, asks: FarmAsks?, made: List<Pair<String, String>>, stackSizes: StackSizes) {
    val asked = asks?.takeUnless { it.isEmpty }
    val askedIds = asked?.asked?.flatMap { it.items }?.mapTo(mutableSetOf()) { it.itemId }.orEmpty()
    val unasked = made.filter { (id, _) -> id !in askedIds }.map { (_, name) -> itemKind(name).first }.distinct()

    div("set-it-to") {
        id = "farm-feeds"
        sectionHeading("Feeds")
        if (asked != null) {
            div("set-it-to__card") {
                if (asked.farmModeCount == 0) {
                    singleRun(worldId, asked.asked.flatMap { it.items }, stackSizes)
                } else {
                    modeHeadlines(worldId, asked.asked, stackSizes)
                }
            }
        }
        if (unasked.isNotEmpty()) {
            p("set-it-to__nothing") { +"Nothing asks for ${joinNames(unasked)}." }
        }
        if (asked != null && asked.farmModeCount > 0) everyMode(asked)
    }
}

/** "Run it about 13.7 h. Stick sets the time: 21,573 at 1,580 / hour." */
private fun FlowContent.runLine(setBy: ItemAsk, lead: String? = null) {
    p("set-it-to__headline") {
        if (lead != null) span("set-it-to__mode") { +lead }
        span("set-it-to__time") { +"Run it about ${runningTime(setBy.hoursLeft!!).removePrefix("~")}." }
        span("set-it-to__what") {
            +"${itemKind(setBy.itemName).first} sets the time: ${formatPlainCount(setBy.left)} at ${formatPlainCount(setBy.ratePerHour.toLong())} / hour."
        }
    }
}

/** A farm without modes: how long it runs, what sets that, and each line with its plans. */
private fun FlowContent.singleRun(worldId: Int, items: List<ItemAsk>, stackSizes: StackSizes) {
    val setBy = items.filter { it.hoursLeft != null }.maxByOrNull { it.hoursLeft!! }
    if (setBy != null) {
        runLine(setBy)
    } else {
        p("set-it-to__headline") {
            span("set-it-to__what") { +"No item it makes for these plans has a measured rate, so there is no time to give." }
        }
    }
    feedRows(worldId, items.sortedByDescending { it.hoursLeft ?: -1.0 }, stackSizes)
}

/** One headline per mode that takes real time, longest first; then the modes that take seconds. */
private fun FlowContent.modeHeadlines(worldId: Int, modes: List<ModeAsk>, stackSizes: StackSizes) {
    val (tokens, timed) = modes.partition { it.isToken }
    timed.sortedByDescending { it.hoursLeft ?: -1.0 }.forEach { mode ->
        val setBy = mode.setBy ?: mode.items.first()
        if (setBy.hoursLeft != null) {
            runLine(setBy, lead = mode.modeName)
        } else {
            p("set-it-to__headline") {
                span("set-it-to__mode") { +(mode.modeName ?: "") }
                span("set-it-to__what") { +"No measured rate, so no time to give." }
            }
        }
        feedRows(worldId, mode.items.sortedByDescending { it.hoursLeft ?: -1.0 }, stackSizes)
    }
    if (tokens.isNotEmpty()) {
        div("set-it-to__tokens") {
            p("set-it-to__tokens-head") {
                val names = tokens.map { (it.modeName ?: "").removeSuffix(" Mode") }
                val lead = if (timed.isEmpty()) "Under a minute" else "Then under a minute"
                +if (tokens.size == 1) "$lead in ${tokens.single().modeName}" else "$lead each in ${joinNames(names)} Mode"
            }
            p("set-it-to__tokens-items") {
                +tokens.flatMap { it.items }.joinToString(" · ") { item ->
                    "${itemKind(item.itemName).first} ${formatPlainCount(item.left)} (${planCounts(item.asks)})"
                }
            }
        }
    }
}

/** The rows, twice: every row for a wide screen, and the first three plus a count for a phone. */
private fun FlowContent.feedRows(worldId: Int, items: List<ItemAsk>, stackSizes: StackSizes) {
    div("feeds__wide") {
        items.forEach { feedRow(worldId, it, stackSizes) }
    }
    div("feeds__narrow") {
        items.take(NARROW_ROWS).forEach { feedRow(worldId, it, stackSizes) }
        val rest = items.drop(NARROW_ROWS)
        if (rest.isNotEmpty()) {
            details("feeds__more") {
                summary("feeds__more-summary") { +moreItemsLabel(rest) }
                rest.forEach { feedRow(worldId, it, stackSizes) }
            }
        }
    }
}

private const val NARROW_ROWS = 3

/** "3 more items, under 10 min each": the second half only when it is true of every one of them. */
internal fun moreItemsLabel(rest: List<ItemAsk>): String {
    val noun = if (rest.size == 1) "item" else "items"
    val quick = rest.all { (it.hoursLeft ?: Double.MAX_VALUE) * 60 < 10 }
    return "${rest.size} more $noun" + if (quick) ", under 10 min each" else ""
}

private fun FlowContent.feedRow(worldId: Int, item: ItemAsk, stackSizes: StackSizes) {
    div("feeds__row") {
        itemName(item.itemId, item.itemName, classes = "feeds__item")
        span("feeds__asked") { quantity(stackSizes.quantityOf(item.itemId, item.left).exact()) }
        span("feeds__time") { +(item.hoursLeft?.let(::runningTime) ?: "no time") }
        span("set-it-to__plans") { planLinks(worldId, item.asks) }
    }
}

/** "Storage System YAMS 28,191 · Copper Library 6,055", each plan a link to its page. */
private fun FlowContent.planLinks(worldId: Int, asks: List<PlanAsk>) {
    asks.forEachIndexed { index, ask ->
        if (index > 0) +" · "
        a(classes = "set-it-to__plan") {
            href = Link.Worlds.world(worldId).project(ask.projectId).to
            +ask.projectName
        }
        +" ${formatPlainCount(ask.left)}"
    }
}

private fun planCounts(asks: List<PlanAsk>): String =
    asks.joinToString(", ") { "${it.projectName} ${formatPlainCount(it.left)}" }

/** "Oak, Acacia, Birch, Cherry and Jungle". */
private fun joinNames(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names.single()
    else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
}

/**
 * Every mode the farm has, asked for or not, with its rate and what the plans ask of it.
 *
 * A mode nobody asks for says so, and says why when another mode makes its item faster: the list
 * is also how a player sees that Azalea Mode is not being skipped by mistake.
 */
private fun FlowContent.everyMode(asks: FarmAsks) {
    val askedById = asks.asked.associateBy { it.modeId }
    val modes = asks.rates.filter { it.modeId != null }.groupBy { it.modeId }
        .values.sortedBy { it.first().modePosition }

    div("set-it-to__every") {
        sectionHeading("Every mode · ${modes.size}")
        div("set-it-to__modes") {
            modes.forEach { rates ->
                val first = rates.first()
                val asked = askedById[first.modeId]
                val shown = asked?.setBy?.let { s -> rates.firstOrNull { it.itemId == s.itemId } }
                    ?: rates.maxBy { it.ratePerHour }
                div("set-it-to__mode-row") {
                    span("set-it-to__mode-name") { +(first.modeName ?: "") }
                    span("set-it-to__mode-rate") {
                        +"${itemKind(itemLabel(shown.itemId, asks)).first} · ${"%,d".format(Locale.ROOT, shown.ratePerHour)} / hour"
                    }
                    span("set-it-to__mode-asked") {
                        if (asked != null) {
                            val setBy = asked.setBy ?: asked.items.first()
                            val plans = asked.planIds.size
                            +"${"%,d".format(Locale.ROOT, setBy.left)} for $plans ${if (plans == 1) "plan" else "plans"}"
                        } else {
                            +notAskedReason(shown.itemId, shown.ratePerHour, asks)
                        }
                    }
                    span("set-it-to__mode-time") {
                        +(asked?.hoursLeft?.let { runningTime(it) } ?: "—")
                    }
                }
            }
        }
    }
}

/** "not asked for: Oak Mode is faster" when the item is asked of a faster mode, else "not asked for". */
private fun notAskedReason(itemId: String, ratePerHour: Int, asks: FarmAsks): String {
    val faster = asks.asked.firstOrNull { mode ->
        mode.items.any { it.itemId == itemId && it.ratePerHour > ratePerHour }
    }
    return if (faster != null) "not asked for: ${faster.modeName} is faster" else "not asked for"
}

/** The item's display name where a plan asked for it, else a name made from its id. */
private fun itemLabel(itemId: String, asks: FarmAsks): String =
    asks.asked.flatMap { it.items }.firstOrNull { it.itemId == itemId }?.itemName
        ?: itemId.substringAfterLast(':').split('_').joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
