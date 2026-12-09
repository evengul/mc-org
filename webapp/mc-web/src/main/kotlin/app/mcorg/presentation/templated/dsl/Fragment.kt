package app.mcorg.presentation.templated.dsl

import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.stream.createHTML

/**
 * Renders [block] as a bare HTML fragment, for a response that is a sibling list of elements or
 * an extension on [FlowContent] that needs a parent to be called on.
 *
 * kotlinx.html has no fragment root, so the block is drawn inside a throwaway `<div>` that is then
 * cut off. Without `prettyPrint = false` the output ends in `</div>\n`, the suffix never matches,
 * and the wrapper's close tag goes out as an orphan (MCO-717).
 */
fun flowFragment(block: FlowContent.() -> Unit): String =
    createHTML(prettyPrint = false).div { block() }
        .removePrefix("<div>").removeSuffix("</div>")
