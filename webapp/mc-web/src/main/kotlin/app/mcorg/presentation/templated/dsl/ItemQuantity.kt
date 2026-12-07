package app.mcorg.presentation.templated.dsl

import java.util.Locale
import kotlinx.html.FlowOrPhrasingContent
import kotlinx.html.span

/** Slots in a shulker box. A box holds 27 stacks of whatever the item stacks to. */
private const val SLOTS_PER_BOX = 27

/** One figure and its unit: `172 sb`, `21 st`, or a bare `57` (unit null). */
data class QuantityPart(val n: Long, val unit: String?)

/**
 * A count of one item, written in the units a player fills (MCO-707, direction B of MCO-608).
 *
 * - **A list row** says how much to fill, rounded *up* to its largest unit, because that is the
 *   number of boxes you need: 296,800 nuggets is `172 sb`, 1,281 packed ice is `21 st`. Below one
 *   stack the exact count shows. See [rounded].
 * - **Where you log** (the open row, a drill node, the resource panel) shows the exact breakdown,
 *   `29 sb 22 st 7`, beside the plain count. See [exact].
 * - **A sum** is never a [Quantity]: rounded boxes don't add up, so a group header or a total is
 *   [formatPlainCount].
 *
 * Stacks follow the item: a banner's box is 27 × 16 = 432. An item that doesn't stack, and an item
 * whose stack size is unknown, is a plain count — never a guess at 64.
 */
class Quantity(val count: Long, val stackSize: Int?) {

    /** Units only mean something for an item that stacks and whose stack size is known. */
    private val stacks: Boolean get() = stackSize != null && stackSize > 1
    private val boxSize: Long get() = SLOTS_PER_BOX.toLong() * (stackSize ?: 0)

    /**
     * Rounded up to the largest unit the count reaches. A count that rounds up to a full box of
     * stacks (1,700 cobblestone is 26.6 stacks) reads `1 sb`, not `27 st`: it is the same box.
     */
    fun rounded(): QuantityPart {
        if (!stacks) return QuantityPart(count, null)
        val stack = stackSize!!.toLong()
        return when {
            count >= boxSize -> QuantityPart(ceilDiv(count, boxSize), SB)
            count >= stack -> {
                val st = ceilDiv(count, stack)
                if (st >= SLOTS_PER_BOX) QuantityPart(1, SB) else QuantityPart(st, ST)
            }
            else -> QuantityPart(count, null)
        }
    }

    /** Every unit, zero parts left out: 51,527 is `29 sb 22 st 7`, 1,281 is `20 st 1`, 0 is `0`. */
    fun exact(): List<QuantityPart> {
        if (!stacks) return listOf(QuantityPart(count, null))
        val stack = stackSize!!.toLong()
        val parts = listOf(
            QuantityPart(count / boxSize, SB),
            QuantityPart((count % boxSize) / stack, ST),
            QuantityPart(count % stack, null),
        ).filter { it.n > 0 }
        return parts.ifEmpty { listOf(QuantityPart(0, null)) }
    }

    /**
     * What a row says beside the figure about the units themselves: a banner's stacks are 16, so
     * "17 st" needs saying which stacks. Null for the usual 64, for a plain count, and below a
     * stack, where no unit is shown.
     */
    fun unitNote(): String? =
        if (stacks && stackSize != 64 && rounded().unit != null) "stacks of $stackSize" else null

    companion object {
        const val SB = "sb"
        const val ST = "st"
        private fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b
    }
}

/** "172 sb", "21 st", "57", "1,234" — for an attribute or a label. A sentence uses [toProse]. */
fun QuantityPart.toText(): String = listOfNotNull(formatPlainCount(n), unit).joinToString(" ")

/**
 * The same figure for a sentence: "172 shulker boxes", "1 stack", "57". `sb` and `st` are
 * figures' units, read beside a number in a row; in prose they are words a player has to decode.
 */
fun QuantityPart.toProse(): String {
    val count = formatPlainCount(n)
    val word = when (unit) {
        Quantity.SB -> if (n == 1L) "shulker box" else "shulker boxes"
        Quantity.ST -> if (n == 1L) "stack" else "stacks"
        else -> return count
    }
    return "$count $word"
}

/** "29 sb 22 st 7". */
fun List<QuantityPart>.toText(): String = joinToString(" ") { it.toText() }

/**
 * Draws a quantity: each figure, then its unit in muted monospace (`components/quantity.css`).
 * [suffix] is a trailing muted word, as the open row's "left".
 */
fun FlowOrPhrasingContent.quantity(parts: List<QuantityPart>, classes: String? = null, suffix: String? = null) {
    // A real space between parts, so the text copies and reads aloud as "29 sb 22 st 7"; the
    // figure and its own unit sit closer, by the unit's margin.
    span(listOfNotNull("quantity", classes).joinToString(" ")) {
        parts.forEachIndexed { i, part ->
            if (i > 0) +" "
            span("quantity__n") { +formatPlainCount(part.n) }
            part.unit?.let { span("quantity__unit") { +it } }
        }
        suffix?.let {
            +" "
            span("quantity__unit") { +it }
        }
    }
}

fun FlowOrPhrasingContent.quantity(part: QuantityPart, classes: String? = null) = quantity(listOf(part), classes)

/**
 * A plain thousands-separated count, for places where the shulker/stack breakdown above would
 * be noise rather than information — a group header saying "24 · 101,121" reads at a glance,
 * where a sum of rounded boxes would not even be right (MCO-478, MCO-707 rule 3).
 */
fun formatPlainCount(n: Long): String = "%,d".format(Locale.ROOT, n)
