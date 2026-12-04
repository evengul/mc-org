package app.mcorg.presentation.templated.dsl

import kotlinx.html.FlowOrPhrasingContent
import kotlinx.html.SPAN
import kotlinx.html.span

/**
 * How large an item is drawn. The glyph's pixel size; the name's type size stays the surface's,
 * because a work row, a chip and the Next up figure set their names in different type already and
 * the glyph has to sit beside that, not replace it (MCO-608, direction B, "Every size").
 */
enum class ItemSize(val px: Int) {
    /** Small-job chips, and anywhere an item sits inside a pill-sized control. */
    CHIP(14),

    /** List rows, the drill view and search. The default: most items are drawn in a list. */
    ROW(16),

    /** Beside a large figure: Next up's 18px quantity. */
    FEATURE(20),
}

/**
 * An item, drawn the one way Seam draws an item: glyph, name, and the kind in muted text after it
 * ("Oak Log block"). MCO-519.
 *
 * Takes an id and a name rather than a domain type, because the surfaces that draw items hold an
 * `Item`, a `ResourceGatheringItem`, an `Activity` or two bare strings between them, and none
 * should have to build a domain object to draw a row. [name] is the catalog's name as stored:
 * the " (Block)" / " (Item)" suffix the catalog carries (it is how `Redstone` stays two different
 * things) is split off here and set as the kind, so no caller strips it by hand. A name without
 * the suffix draws with no kind.
 *
 * - [nameClasses] are added to the name's span, so a surface keeps its own type size, its done
 *   line-through and its mobile overrides on a class it already owns.
 * - [flags] are attributes of the line, written as muted text — "· farm-scale" — never as pills.
 * - [trailing] is the slot for what follows the item on one line: a quantity (MCO-707 puts the
 *   shulker-box count here, beside the name, in this same component), a "feeds" note, a rate.
 *
 * The glyph is decorative here (`aria-hidden`): the name beside it says what it is, and a label
 * on the mark would make a screen reader say every item twice. Every class this emits has a rule
 * in `components/item-name.css` or `components/item-glyph.css`, both in [StylesheetBundle];
 * `ItemNameTest` checks that.
 */
fun FlowOrPhrasingContent.itemName(
    itemId: String,
    name: String,
    size: ItemSize = ItemSize.ROW,
    nameClasses: String? = null,
    flags: List<String> = emptyList(),
    classes: String? = null,
    /** A chip has no room for it, and on the MCO-608 boards draws none. */
    showKind: Boolean = size != ItemSize.CHIP,
    trailing: SPAN.() -> Unit = {},
) {
    val (bare, kind) = itemKind(name)
    span(listOfNotNull("item-name", "item-name--${size.px}", classes).joinToString(" ")) {
        itemGlyph(itemId, size = size.px, labelled = false)
        span(listOfNotNull("item-name__name", nameClasses).joinToString(" ")) { +bare }
        if (kind != null && showKind) span("item-name__kind") { +kind }
        flags.forEach { flag -> span("item-name__flag") { +"· $flag" } }
        trailing()
    }
}

/**
 * Splits a catalog name into the name a person reads and its kind: "Oak Log (Block)" is
 * `"Oak Log" to "block"`. Only the two suffixes the catalog writes are kinds; any other trailing
 * parenthetical is part of the name and is left alone rather than guessed at.
 */
fun itemKind(name: String): Pair<String, String?> = when {
    name.endsWith(" (Block)") -> name.removeSuffix(" (Block)") to "block"
    name.endsWith(" (Item)") -> name.removeSuffix(" (Item)") to "item"
    else -> name to null
}
