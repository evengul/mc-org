package app.mcorg.presentation.templated.dsl

import kotlinx.html.ButtonType
import kotlinx.html.DIV
import kotlinx.html.FlowContent
import kotlinx.html.INPUT
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.unsafe

/**
 * The item search's field: its input, its clear button and the list `/items/search` fills. Every
 * item search in the app renders this, so the field looks and clears the same everywhere.
 *
 * What a host does with a pick differs (item-search.js fills a combo, resource-panel.js and
 * farm-modal.js act on the option), so the pick stays with the host: [input] and [results] are for
 * the host's own ids and data attributes. The input carries `name="q"`, which is what htmx sends
 * as the query on a GET, and nothing else from the enclosing form.
 *
 * The × shows only while the input holds text (`:placeholder-shown`, item-search.css), so the
 * placeholder must not be blank. item-search.js empties the field, and the combo's pick if the
 * field sits in one.
 */
fun FlowContent.itemSearchField(
    resultsId: String,
    inputId: String? = null,
    placeholder: String = "Search items by name...",
    /** `hx-vals` for the search, e.g. the version range the results must exist in. */
    searchVals: String? = null,
    inputClasses: String = "form-control item-search-input",
    input: INPUT.() -> Unit = {},
    results: DIV.() -> Unit = {},
) {
    div("item-search-field") {
        input(type = InputType.text, classes = inputClasses) {
            inputId?.let { id = it }
            name = "q"
            this.placeholder = placeholder
            autoComplete = "off"
            attributes["hx-get"] = "/items/search"
            attributes["hx-trigger"] = "input changed delay:300ms"
            attributes["hx-target"] = "#$resultsId"
            attributes["hx-swap"] = "innerHTML"
            searchVals?.let { attributes["hx-vals"] = it }
            input()
        }
        button(type = ButtonType.button, classes = "item-search-clear") {
            attributes["aria-label"] = "Clear search"
            unsafe { +lucideSvg("x", 18) }
        }
        div("item-search-results") {
            id = resultsId
            results()
        }
    }
}
