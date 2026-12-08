package app.mcorg.presentation.templated.dsl

import kotlinx.html.DIV
import kotlinx.html.FlowContent
import kotlinx.html.P
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.p

/**
 * A page or a section with nothing in it yet: a centred heading, a line saying what would be
 * here, and the way to put something there (`components/empty-state.css`). For a list that is
 * empty inside a page that is not, use [emptyNote].
 *
 * @param glyph drawn above the heading, for a page's first-run state (the Worlds page).
 * @param pageHeading true when the empty state is the whole page, so its heading is the page's `h1`.
 * @param body the line under the heading.
 * @param richBody the same line when it needs markup (a bold term); takes the place of [body].
 * @param actions the buttons or links out of the empty state.
 * @param panel true for an empty section under a page header that starts on the left: drawn as a
 *   bordered panel, start-aligned, so it lines up with the header instead of floating mid-page.
 */
fun FlowContent.emptyState(
    heading: String,
    body: String? = null,
    id: String? = null,
    glyph: (DIV.() -> Unit)? = null,
    pageHeading: Boolean = false,
    richBody: (P.() -> Unit)? = null,
    panel: Boolean = false,
    actions: (DIV.() -> Unit)? = null,
) {
    div(if (panel) "empty-state empty-state--panel" else "empty-state") {
        if (id != null) this.id = id
        if (glyph != null) div("empty-state__glyph") { glyph() }
        if (pageHeading) h1("empty-state__heading") { +heading } else h2("empty-state__heading") { +heading }
        when {
            richBody != null -> p("empty-state__body") { richBody() }
            body != null -> p("empty-state__body") { +body }
        }
        if (actions != null) {
            div("empty-state__actions") { actions() }
        }
    }
}

/**
 * The one line a list shows when it has no rows: "No tasks yet.", "No source selected". Muted
 * body text with no box of its own, so it sits wherever the list would have been. A list whose
 * rows are a component (`person-row`, `data-table`, `task-list`) keeps its row and puts this in it.
 */
fun FlowContent.emptyNote(text: String, id: String? = null, classes: String? = null) {
    p(if (classes == null) "empty-note" else "empty-note $classes") {
        if (id != null) this.id = id
        +text
    }
}

fun FlowContent.emptyStateCards(id: String? = null, block: FlowContent.() -> Unit) {
    div("empty-state-cards") {
        if (id != null) this.id = id
        block()
    }
}
