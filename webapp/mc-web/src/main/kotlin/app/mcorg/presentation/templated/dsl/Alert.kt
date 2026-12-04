package app.mcorg.presentation.templated.dsl

import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxOutOfBands
import kotlinx.html.BODY
import kotlinx.html.BUTTON
import kotlinx.html.ButtonType
import kotlinx.html.LI
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.id
import kotlinx.html.p
import kotlinx.html.li
import kotlinx.html.script
import kotlinx.html.stream.createHTML
import kotlinx.html.ul
import kotlinx.html.unsafe

const val ALERT_CONTAINER_ID = "alert-container"

fun BODY.alertContainer() {
    ul {
        id = ALERT_CONTAINER_ID
    }
}

enum class AlertType {
    SUCCESS,
    ERROR,
    WARNING,
    INFO
}

fun LI.createAlert(
    id: String,
    type: AlertType,
    title: String,
    message: String? = null,
    autoClose: Boolean = type == AlertType.INFO || type == AlertType.SUCCESS,
    closeAfterMs: Int = 3000,
) {
    this.id = id
    classes = setOf("alert-dialog") + when (type) {
        AlertType.SUCCESS -> setOf("alert-dialog--success")
        AlertType.ERROR -> setOf("alert-dialog--error")
        AlertType.WARNING -> setOf("alert-dialog--warning")
        AlertType.INFO -> setOf("alert-dialog--info")
    } + when (autoClose) {
        true -> setOf("alert-dialog--auto-close")
        false -> emptySet()
    }

    if (autoClose) {
        script {
            unsafe {
                +"setTimeout(() => { document.getElementById('$id')?.remove() }, $closeAfterMs);"
            }
        }
    }
    // A plain glyph button, like .modal__close-btn. iconButton would draw its 48px SVG in an
    // unstyled button, the largest thing in the toast.
    button(type = ButtonType.button, classes = "alert-dialog__close-button") {
        attributes["aria-label"] = "Dismiss"
        attributes["onclick"] = "document.getElementById('$id')?.remove()"
        +"×"
    }
    p {
        classes = setOf("alert-dialog__title")
        +title
    }
    message?.takeIf { it.isNotBlank() }?.let {
        p {
            classes = setOf("alert-dialog__message")
            +it
        }
    }
}

/** How long an undo stays on offer. Long enough to read the toast and reach the button. */
const val UNDO_TOAST_MS = 10_000

/**
 * Tier 3 of the destructive-action rule (docs-ia, Q6): a reversible row action asks nothing, and
 * answers with this toast, whose button puts back what the action took. Appended out of band into
 * `#alert-container`, so a handler concatenates it with its usual response.
 *
 * [undo] sets the button's request (verb, url, values, target, swap). The toast removes itself once
 * that request succeeds, and otherwise after [UNDO_TOAST_MS] unless [expires] is false.
 *
 * @param id unique per thing undone (`undo-resource-42`), so two removals in a row are two toasts.
 */
fun undoToast(
    id: String,
    title: String,
    message: String? = null,
    label: String = "Undo",
    expires: Boolean = true,
    undo: BUTTON.() -> Unit,
): String =
    createHTML().ul {
        hxOutOfBands("beforeend:#$ALERT_CONTAINER_ID")
        li {
            createAlert(id, AlertType.SUCCESS, title, message, autoClose = expires, closeAfterMs = UNDO_TOAST_MS)
            ghostButton(small = true, classes = "alert-dialog__undo") {
                type = ButtonType.button
                undo()
                hxOnSuccess("document.getElementById('$id')?.remove()")
                +label
            }
        }
    }
