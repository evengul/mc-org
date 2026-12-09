package app.mcorg.presentation.templated.dsl

import app.mcorg.item.ItemGlyph
import app.mcorg.item.ItemGlyphSprites
import kotlinx.html.FlowOrPhrasingContent

/**
 * Item glyph for [itemId] — one of the 74 Seam-drawn Minecraft item icons.
 *
 * Emitted as a bare `<svg>` that draws its symbol from [ItemGlyphSprites.sprite] with `<use>`,
 * because the tint works by inheriting `currentColor` from a CSS class, and an `<img src="…svg">`
 * cannot do that: the referenced document is isolated and never sees the page's colour. The
 * stroke and fill the drawings share are on `.item-glyph` in item-glyph.css (MCO-655).
 *
 * An id no rule covers draws [ItemGlyphSprites.UNMAPPED], a crossed box in `--red` at low opacity,
 * rather than a plausible generic item. A fallback that looks like a real icon is never reported:
 * the page looks fine, so nobody says anything, and the gap persists until someone happens to
 * notice the wrong picture. Making the gap visible turns every reader into a detector, which is the
 * cheap half of the MCO-475 alerting.
 *
 * The tint class comes from the id's own prefix (`cyan_wool` → `.item-glyph--cyan`), so no caller
 * has to know which axis a glyph varies along. Colours live in
 * `static/styles/components/item-glyph.css`; nothing here sets an inline style.
 */
fun FlowOrPhrasingContent.itemGlyph(
    itemId: String,
    size: Int = 16,
    /**
     * False beside a written name ([itemName]): the glyph is then decoration, and a label on it
     * makes a screen reader say the item twice. True where the glyph stands alone.
     */
    labelled: Boolean = true,
    vararg extraClasses: String,
) {
    val glyph = ItemGlyph.resolve(itemId)
    val symbol = glyph?.name?.takeIf { it in ItemGlyphSprites.names() }
    val tint = ItemGlyph.tint(itemId)

    val classes = buildList {
        add("item-glyph")
        if (symbol == null) add("item-glyph--unmapped") else tint?.let { add("item-glyph--${it.replace('_', '-')}") }
        addAll(extraClasses)
    }.joinToString(" ")

    val a11y = if (labelled) "role=\"img\" aria-label=\"${ItemGlyph.bare(itemId)}\"" else "aria-hidden=\"true\""
    renderGlyphSvg(classes, size, ItemGlyphSprites.symbolHref(symbol ?: ItemGlyphSprites.UNMAPPED), a11y)
}

private fun FlowOrPhrasingContent.renderGlyphSvg(classes: String, size: Int, symbolHref: String, a11y: String) {
    // Width and height stay on the element: without them a page whose stylesheet failed draws
    // every glyph at the 300x150 default. The viewBox is the symbol's.
    // Built before the unaryPlus: inside onTagContentUnsafe, `+"a" + "b"` parses as
    // unaryPlus("a").plus("b"), not as string concatenation.
    val svg = """<svg class="$classes" width="${size}px" height="${size}px" $a11y><use href="$symbolHref"/></svg>"""
    consumer.onTagContentUnsafe { +svg }
}
