package app.mcorg.presentation.templated.dsl

import kotlinx.html.FlowContent
import kotlinx.html.div

/**
 * The navigation progress bar (MCO-820): a lapis line across the top of the page that says a
 * clicked link or a submitted form is on its way. `pageShell` draws it once, empty and hidden;
 * `nav-progress.js` adds `is-active` when a navigation has taken 200 ms, and takes it away on
 * `pageshow`. Warm pages arrive before it shows, so in practice it appears on the first page after
 * the database has gone to sleep.
 *
 * It is decoration for sighted users: the browser already tells a screen reader that a page is
 * loading, so it is hidden from the accessibility tree.
 */
fun FlowContent.navProgress() {
    div("nav-progress") {
        attributes["data-nav-progress"] = ""
        attributes["aria-hidden"] = "true"
    }
}
