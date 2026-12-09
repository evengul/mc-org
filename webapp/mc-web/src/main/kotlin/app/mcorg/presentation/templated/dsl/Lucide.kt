package app.mcorg.presentation.templated.dsl

/**
 * The inline [Lucide](https://lucide.dev) icons the app still draws: the breadcrumb's chevron, and
 * the item search's clear (an icon, since the checklist keeps the "×" character out of its rows).
 * Everything else on the Worlds page was words instead of icons (MCO-733), and `lucide()`, which
 * emitted an icon as a child of any element, went with it.
 *
 * It is a string, for a parent that is phrasing content (a `span`). Colour and stroke come from
 * the `svg.icon` rule in pages/worlds.css.
 */
fun lucideSvg(name: String, size: Int = 16, vararg extraClasses: String): String {
    val classes = (listOf("icon") + extraClasses).joinToString(" ")
    return """<svg class="$classes" width="${size}px" height="${size}px" viewBox="0 0 24 24" aria-hidden="true">${lucidePath(name)}</svg>"""
}

private fun lucidePath(name: String): String = when (name) {
    "chevron-right" -> """<path d="m9 18 6-6-6-6"/>"""
    "x" -> """<path d="M18 6 6 18"/><path d="m6 6 12 12"/>"""
    else -> ""
}
