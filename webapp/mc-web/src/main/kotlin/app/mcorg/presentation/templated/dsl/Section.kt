package app.mcorg.presentation.templated.dsl

import kotlinx.html.DIV
import kotlinx.html.SPAN
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.span

/**
 * The one way a block of a page is named: an uppercase label, and an optional muted note beside
 * it that says what the block holds or how it is ordered (`components/section.css`). It is the
 * roadmap's label + note (2026-09), the newest of the seven heading patterns it replaced
 * (MCO-606), and the one the design rounds start from.
 *
 * The label is a heading to assistive technology (`role="heading"`), so a page reads as an
 * outline. [level] is its depth under the page's `h1`: 2 for a block of the page or of a panel,
 * 3 for a part of a section (a form inside a settings section), which is drawn in sentence case
 * so it reads as part of the labelled block above it.
 *
 * A `span` drawn as a block, so it is valid inside a `summary` and still starts its own line.
 *
 * The note is drawn right after the label, so a caller that lays them out side by side does so
 * on the element that holds both (`rmg-gathering__head` and friends).
 *
 * @param classes the caller's own hooks on the label (`picker__label`, …), appended.
 * @param block the label's content when it is more than text (a count in its own span).
 */
fun FlowContent.sectionHeading(
    label: String? = null,
    note: String? = null,
    level: Int = 2,
    classes: String? = null,
    block: (SPAN.() -> Unit)? = null,
) {
    span(if (classes == null) "section-heading" else "section-heading $classes") {
        attributes["role"] = "heading"
        attributes["aria-level"] = level.toString()
        if (label != null) +label
        block?.invoke(this)
    }
    if (note != null) span("section-note") { +note }
}

/**
 * A stacked block of a page: its [sectionHeading], an optional [subtitle] sentence, then the
 * body. Settings, profile, admin and the device-link page are built from these.
 */
fun FlowContent.section(
    title: String? = null,
    subtitle: String? = null,
    tight: Boolean = false,
    card: Boolean = false,
    id: String? = null,
    block: DIV.() -> Unit,
) {
    val sectionClasses = buildString {
        append("section")
        if (tight) append(" section--tight")
    }
    val bodyClasses = buildString {
        append("section__body")
        if (card) append(" section__card")
    }
    section(sectionClasses) {
        if (id != null) this.id = id
        if (title != null || subtitle != null) {
            div("section__heading") {
                title?.let { sectionHeading(it) }
                subtitle?.let { p("section__subtitle") { +it } }
            }
        }
        div(bodyClasses) {
            block()
        }
    }
}
