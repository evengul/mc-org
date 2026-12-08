package app.mcorg.presentation

import kotlinx.html.FlowContent
import kotlinx.html.HTMLTag
import kotlinx.html.div

fun HTMLTag.hxGet(value: String) {
    attributes += "hx-get" to value
}

fun HTMLTag.hxPost(value: String) {
    attributes += "hx-post" to value
}

fun HTMLTag.hxPut(value: String) {
    attributes += "hx-put" to value
}

fun HTMLTag.hxPatch(value: String) {
    attributes += "hx-patch" to value
}

/**
 * Asks before this element's request goes out, in the page's one confirm dialog
 * (`confirmModal()`, filled in by `confirmation-modal.js`). Works for any verb: put it on the
 * element that sends the request, a `form` included.
 *
 * This is tier 1 and tier 2 of the destructive-action rule (docs-ia, Q6). Tier 3, a reversible
 * row action, asks nothing and answers with an undo toast instead (`undoToast`).
 *
 * @param title the dialog's heading.
 * @param confirmLabel the confirm button's text: the verb, as the trigger names it ("Remove",
 *   "Revoke", "Cancel invitation"). There is no default; a dialog whose button says "Delete" over
 *   an action that deletes nothing was the reason this parameter is required.
 * @param cancelLabel the button that backs out. Override it when "Cancel" would read as the verb,
 *   as it does beside "Cancel invitation".
 * @param confirmText text the user must type before the confirm button enables (tier 1: the name
 *   of the thing that goes, with everything under it).
 */
fun HTMLTag.hxConfirm(
    title: String,
    confirmLabel: String,
    description: String? = null,
    warning: String? = null,
    confirmText: String? = null,
    cancelLabel: String = "Cancel",
) {
    // The attribute is what makes htmx raise htmx:confirm for this element; the listener in
    // confirmation-modal.js prevents its native confirm() and opens the dialog instead.
    attributes += "hx-confirm" to title
    attributes += "data-confirm" to "true"
    attributes += "data-confirm-title" to title
    attributes += "data-confirm-label" to confirmLabel
    attributes += "data-confirm-cancel-label" to cancelLabel
    description?.let { attributes += "data-confirm-description" to it }
    warning?.let { attributes += "data-confirm-warning" to it }
    confirmText?.let { attributes += "data-confirm-text" to it }
}

/** A DELETE behind [hxConfirm]. */
fun HTMLTag.hxDeleteWithConfirm(
    url: String,
    title: String,
    confirmLabel: String,
    description: String? = null,
    warning: String? = null,
    confirmText: String? = null,
    cancelLabel: String = "Cancel",
) {
    hxDelete(url)
    hxConfirm(title, confirmLabel, description, warning, confirmText, cancelLabel)
}

fun HTMLTag.hxDelete(value: String) {
    attributes += "hx-delete" to value
}

fun HTMLTag.hxSwap(value: String) {
    attributes += "hx-swap" to value
}

fun HTMLTag.hxTarget(value: String) {
    attributes += "hx-target" to value
}

fun HTMLTag.hxTrigger(value: String) {
    attributes += "hx-trigger" to value
}

fun HTMLTag.hxIndicator(value: String) {
    attributes += "hx-indicator" to value
}

fun HTMLTag.hxOutOfBands(locator: String) {
    attributes += "hx-swap-oob" to locator
}

/**
 * What an element does once its own htmx request has answered below 400. A closed set, not a
 * script: htmx compiles `hx-on` strings with the Function constructor, which the CSP refuses
 * (MCO-790). Each action is a token in `data-on-success`, run by the one listener in
 * `scripts/dom-actions.js`, and means exactly what the `data-` verb of the same name means there.
 *
 * To add one: a line here, and a line in `dom-actions.js`'s `ON_SUCCESS` map under the same token.
 * `ScriptBundleTest` fails when a token has no entry there. A behaviour that belongs to one
 * feature usually needs no token: `reset` fires the form's native `reset` event, which the
 * feature's own script can listen for (the farm modal and the task and comment forms do).
 */
sealed interface OnSuccess {
    val token: String

    /** `form.reset()`. */
    data object Reset : OnSuccess { override val token = "reset" }

    /** Closes the dialog the element sits in, as `data-close-dialog`. */
    data object CloseDialog : OnSuccess { override val token = "close-dialog" }

    /** Removes the element's closest ancestor matching [selector], as `data-remove-closest`. */
    data class RemoveClosest(val selector: String) : OnSuccess { override val token = "remove-closest" }

    /**
     * Empties the element's own value: a file input once its upload is sent, so picking the same
     * file again still fires a change, and the bytes do not ride along with every later post.
     */
    data object ClearValue : OnSuccess { override val token = "clear-value" }

    companion object {
        /** Every token, for `ScriptBundleTest`. A new action is added here too. */
        val tokens: List<String> = listOf(Reset.token, CloseDialog.token, RemoveClosest("").token, ClearValue.token)
    }
}

/**
 * Runs [actions] after this element's own request answered below 400.
 *
 * htmx events bubble, so a form also hears the requests of the htmx elements inside it (an item
 * search, say). The listener acts only on the element the request came from, which keeps those
 * from resetting or closing it.
 */
fun HTMLTag.hxOnSuccess(vararg actions: OnSuccess) {
    require(actions.isNotEmpty()) { "hxOnSuccess needs at least one action" }
    val removals = actions.filterIsInstance<OnSuccess.RemoveClosest>()
    require(removals.size <= 1) { "one RemoveClosest per element: its selector has one attribute" }
    attributes["data-on-success"] = actions.joinToString(" ") { it.token }
    removals.singleOrNull()?.let {
        // An argument rides in its own attribute: a selector can hold spaces, a token list cannot.
        attributes["data-on-success-remove-closest"] = it.selector
    }
}

fun HTMLTag.hxInclude(value: String) {
    attributes += "hx-include" to value
}

/**
 * A placeholder that fetches [url] with the page and is replaced by the response.
 *
 * It replaces *itself* (outerHTML) rather than filling a slot that keeps the request on it,
 * because htmx 4 runs here with `implicitInheritance` (`Layout.kt`): an element inherits its
 * ancestors' hx-get and hx-trigger. Content left inside an element carrying `hx-trigger="load"`
 * inherits both, so every control in the response fires that GET again on arrival, into its own
 * target. On the project page that replaced the whole plan with a picker, and with the bulk-answer
 * control (MCO-504). A slot that has to stay wraps this placeholder; it never carries the request.
 */
fun FlowContent.loadOnArrival(url: String) {
    div {
        hxGet(url)
        hxTrigger("load")
        hxTarget("this")
        hxSwap("outerHTML")
    }
}

/**
 * A placeholder inside the `<details>` with id [detailsId] that fetches [url] the first time the
 * fold opens, and is replaced by the response (MCO-819).
 *
 * The request sits on the placeholder, never on the `details`, for [loadOnArrival]'s reason:
 * everything left inside an element carrying hx-get + hx-trigger inherits both.
 *
 * The trigger names the fold by id because `toggle` does not bubble, and because htmx 4.0.0 never
 * fires `toggle from:closest details` (probed in Chromium, 2026-12-08); `toggle from:#id` does.
 */
fun FlowContent.loadOnOpen(url: String, detailsId: String) {
    div {
        hxGet(url)
        hxTrigger("toggle once from:#$detailsId")
        hxTarget("this")
        hxSwap("outerHTML")
    }
}
