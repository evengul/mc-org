package app.mcorg.presentation.templated.idea.createwizard

import kotlinx.html.HTMLTag
import kotlinx.html.unsafe

/**
 * Stands in for an item id in a row template. `design-form.js` replaces it in every attribute of
 * the copy, one attribute at a time, so an id from the catalog never passes through innerHTML.
 */
internal const val ITEM_TOKEN = "__ITEM__"

/**
 * A `<template>` holding markup the form copies client-side (`design-form.js`), so a row added in
 * the browser is drawn by the same Kotlin as one the server renders.
 *
 * [templateAttributes] name the placeholders the content carries (`data-item-token`, …), which is how the
 * script learns them without the server writing them into it. Raw, because kotlinx.html offers
 * `template` only on PhrasingContent and these sit in flow content. [content] is markup rendered
 * by kotlinx.html; the attribute values are this package's constants.
 */
internal fun HTMLTag.formTemplate(templateAttributes: Map<String, String>, content: String) {
    val attrs = templateAttributes.entries.joinToString("") { (name, value) ->
        " $name=\"${value.replace("&", "&amp;").replace("\"", "&quot;")}\""
    }
    unsafe { raw("<template$attrs>$content</template>") }
}
