package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.idea.toParams
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.items.OFFER_EXPERIENCE_PARAM
import app.mcorg.presentation.templated.dsl.itemSearchField
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.hiddenInput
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
    /** Offer Experience as well as items: only what a way makes can be experience (MCO-834). */
    offerExperience: Boolean = false,
) {
    div(("item-search-combo $extraClasses").trim()) {
        if (labelText != null) {
            label {
                inputId?.let { htmlFor = it }
                +labelText
            }
        }

        // Save posts the input's `q` too; the design's parsing reads its fields by prefix and ignores it.
        itemSearchField(
            resultsId = "item-search-results-$scope",
            inputId = inputId,
            placeholder = placeholder,
            searchVals = versionRange.toSearchVals(offerExperience),
            input = {
                ariaLabel?.let { attributes["aria-label"] = it }
            },
        )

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
fun MinecraftVersionRange.toSearchVals(offerExperience: Boolean = false): String {
    val (type, from, to) = toParams()
    val experience = if (offerExperience) ""","$OFFER_EXPERIENCE_PARAM":"true"""" else ""
    return """{"versionRangeType":"$type","versionFrom":"$from","versionTo":"$to"$experience}"""
}
