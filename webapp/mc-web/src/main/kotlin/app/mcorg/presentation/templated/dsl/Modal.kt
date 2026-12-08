package app.mcorg.presentation.templated.dsl

import kotlinx.html.*

const val CONFIRM_MODAL_ID = "confirm-modal"

/**
 * Every dialog in the app: a `dialog.modal-backdrop` holding a heading and a body
 * (`components/modal.css`). A button opens it with `data-open-dialog="<id>"`, and one inside it
 * closes it with `data-close-dialog` (`scripts/dom-actions.js`).
 *
 * A dialog that submits writes its own `form` inside [body]. An htmx form closes the dialog in
 * `hxOnSuccess("this.reset(); this.closest('dialog')?.close()")`: closing only on success is what
 * keeps a validation message visible in the dialog (MCO-591).
 *
 * @param title the heading's text. Null leaves the heading empty, for a dialog whose script
 *   fills it in when it opens.
 * @param headingId an id on the heading, for `aria-labelledby` or a script that writes it.
 * @param closeButton a × button before the heading that closes the dialog.
 * @param dialog extra attributes on the `dialog` element itself (role, aria, a backdrop click).
 */
fun FlowContent.modal(
    id: String,
    title: String? = null,
    headingId: String? = null,
    closeButton: Boolean = false,
    dialog: DIALOG.() -> Unit = {},
    body: DIV.() -> Unit,
) {
    dialog {
        this.id = id
        classes = setOf("modal-backdrop")
        dialog()
        div("modal") {
            if (closeButton) {
                button(classes = "modal__close-btn") {
                    type = ButtonType.button
                    attributes["aria-label"] = "Close"
                    attributes["data-close-dialog"] = ""
                    +"×"
                }
            }
            div("modal__heading") {
                if (headingId != null) this.id = headingId
                if (title != null) +title
            }
            div("modal__body") { body() }
        }
    }
}

/**
 * The row of buttons at the foot of a [modal]. It belongs inside the body: `.modal__actions`
 * has no padding of its own, so outside it the buttons sit on the dialog's edge.
 */
fun FlowContent.modalActions(block: DIV.() -> Unit) {
    div("modal__actions") { block() }
}

/**
 * The one confirm dialog, rendered once per page by `pageShell`. `confirmation-modal.js` fills its
 * heading, description, warning, type-to-confirm field and both button labels from the trigger
 * that opened it (`hxConfirm`). The buttons are empty here on purpose: the confirm button says
 * what the trigger does, and only the trigger knows that.
 */
fun BODY.confirmModal() {
    modal(
        id = CONFIRM_MODAL_ID,
        headingId = "$CONFIRM_MODAL_ID-title",
        closeButton = true,
        dialog = {
            attributes["role"] = "dialog"
            attributes["aria-labelledby"] = "$CONFIRM_MODAL_ID-title"
            attributes["aria-describedby"] = "$CONFIRM_MODAL_ID-description"
            attributes["data-close-on-backdrop"] = ""
        },
    ) {
        p {
            id = "$CONFIRM_MODAL_ID-description"
            classes = setOf("modal__description")
        }

        div {
            id = "$CONFIRM_MODAL_ID-warning"
            classes = setOf("modal__warning")
        }

        div {
            id = "$CONFIRM_MODAL_ID-input-container"
            classes = setOf("is-hidden")

            // Its own class: the shared label style is upper case, and the name to type is matched
            // exactly, so the label has to show it as it is spelled.
            label(classes = "modal__confirm-label") {
                htmlFor = "$CONFIRM_MODAL_ID-input"
                id = "$CONFIRM_MODAL_ID-input-label"
            }

            input {
                type = InputType.text
                id = "$CONFIRM_MODAL_ID-input"
                attributes["autocomplete"] = "off"
            }

            p {
                id = "$CONFIRM_MODAL_ID-validation-error"
                classes = setOf("modal__error", "is-hidden")
                +"Text does not match"
            }
        }

        modalActions {
            secondaryButton {
                id = "$CONFIRM_MODAL_ID-cancel-btn"
                type = ButtonType.button
                attributes["data-close-dialog"] = ""
            }
            dangerButton {
                id = "$CONFIRM_MODAL_ID-confirm-btn"
                type = ButtonType.button
                disabled = true
            }
        }
    }
}
