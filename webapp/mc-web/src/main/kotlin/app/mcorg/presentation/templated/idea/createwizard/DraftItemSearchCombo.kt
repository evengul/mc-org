package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.idea.toParams
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.button
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.span

/**
 * The item-search combo, scoped to its own container so a page can carry several (MCO-417).
 *
 * `/items/search` renders each option as a `.item-search-option`, and `scripts/item-search.js`
 * picks it with one document listener, resolving the fields from the clicked option's own combo.
 * The design form has two kinds of consumer in one `<form>` (Materials and, since MCO-412, one
 * per way to run or build it), which is what forced that: a handler addressing ids it knows in
 * advance, defined once per consumer, is two globals of one name where the later one wins. That
 * collision is why productions shipped with a raw text field instead of a search.
 *
 * Every combo in the app renders these class hooks. An id remains only where a label points at it.
 */
fun FlowContent.draftItemSearchCombo(
    scope: String,
    versionRange: MinecraftVersionRange,
    placeholder: String = "Search items by name...",
    inputId: String? = null,
    /** Extra classes on the combo root, so a caller can size it without adding a wrapper. */
    extraClasses: String = "",
    /** Rendered as the combo's first child, where `.item-search-combo`'s column gap applies to it. */
    labelText: String? = null,
    /** The input's accessible name where a visible label would only repeat the heading above it. */
    ariaLabel: String? = null,
) {
    div(("item-search-combo $extraClasses").trim()) {
        if (labelText != null) {
            label {
                inputId?.let { htmlFor = it }
                +labelText
            }
        }

        div("item-search-field") {
            input(type = InputType.text, classes = "form-control item-search-input") {
                inputId?.let { id = it }
                // What htmx sends as the query: on a GET it sends the triggering input's own value,
                // and nothing from the enclosing form. Save posts it too, and the design's parsing
                // reads its fields by prefix, so `q` is ignored there.
                name = "q"
                this.placeholder = placeholder
                ariaLabel?.let { attributes["aria-label"] = it }
                autoComplete = "off"
                attributes["hx-get"] = "/items/search"
                attributes["hx-trigger"] = "input changed delay:300ms"
                attributes["hx-target"] = "#item-search-results-$scope"
                attributes["hx-swap"] = "innerHTML"
                attributes["hx-vals"] = versionRange.toSearchVals()
            }
            // Shown only while the input holds text (`:placeholder-shown`, item-search.css), so it needs
            // no script to appear. item-search.js empties the combo — text, pick and results.
            button(type = ButtonType.button, classes = "item-search-clear") {
                attributes["aria-label"] = "Clear search"
                +"×"
            }
            div("item-search-results") {
                id = "item-search-results-$scope"
            }
        }

        hiddenInput(classes = "item-search-selected-id")
        span("item-selected-label item-search-selected-label")
    }
}

/**
 * `hx-vals` carrying the draft's version range, so results match the versions the idea claims.
 * Plain JSON: htmx evaluates no `js:` value (MCO-790), and the query is the input's own `name`.
 *
 * Mirrors what `handleSearchItems` feeds to `ValidateIdeaMinecraftVersionStep`. The values are
 * version strings and the range's type, never anything a user typed.
 */
fun MinecraftVersionRange.toSearchVals(): String {
    val (type, from, to) = toParams()
    return """{"versionRangeType":"$type","versionFrom":"$from","versionTo":"$to"}"""
}
