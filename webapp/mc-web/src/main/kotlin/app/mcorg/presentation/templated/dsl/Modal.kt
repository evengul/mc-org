package app.mcorg.presentation.templated.dsl

import kotlinx.html.*

const val CONFIRM_DELETE_MODAL_ID = "confirm-delete-modal"

/**
 * Every dialog in the app: a `dialog.modal-backdrop` holding a heading and a body
 * (`components/modal.css`). Open it with `document.getElementById(id).showModal()`.
 *
 * A dialog that submits writes its own `form` inside [body]. An htmx form closes the dialog in
 * `hxOnSuccess("this.reset(); this.closest('dialog')?.close()")`: closing only on success is what
 * keeps a validation message visible in the dialog (MCO-591).
 *
 * @param title the heading's text. Null leaves the heading empty, for a dialog whose script
 *   fills it in when it opens.
 * @param headingId an id on the heading, for `aria-labelledby` or a script that writes it.
 * @param onClose when given, a × button before the heading that runs this script.
 * @param dialog extra attributes on the `dialog` element itself (role, aria, a backdrop click).
 */
fun FlowContent.modal(
    id: String,
    title: String? = null,
    headingId: String? = null,
    onClose: String? = null,
    dialog: DIALOG.() -> Unit = {},
    body: DIV.() -> Unit,
) {
    dialog {
        this.id = id
        classes = setOf("modal-backdrop")
        dialog()
        div("modal") {
            if (onClose != null) {
                button(classes = "modal__close-btn") {
                    type = ButtonType.button
                    attributes["onclick"] = onClose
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
 * The one delete confirmation, rendered once per page by `pageShell`. `confirmation-modal.js`
 * fills its heading, description, warning and type-to-confirm field from the `hx-delete`
 * trigger that opened it (`hxDeleteWithConfirm`).
 */
fun BODY.confirmDeleteModal() {
    modal(
        id = CONFIRM_DELETE_MODAL_ID,
        headingId = "$CONFIRM_DELETE_MODAL_ID-title",
        onClose = "window.closeDeleteConfirmModal()",
        dialog = {
            attributes["role"] = "dialog"
            attributes["aria-labelledby"] = "$CONFIRM_DELETE_MODAL_ID-title"
            attributes["aria-describedby"] = "$CONFIRM_DELETE_MODAL_ID-description"
            attributes["onclick"] = "if(event.target===this)this.close()"
        },
    ) {
        p {
            id = "$CONFIRM_DELETE_MODAL_ID-description"
            classes = setOf("modal__description")
        }

        div {
            id = "$CONFIRM_DELETE_MODAL_ID-warning"
            classes = setOf("modal__warning")
        }

        div {
            id = "$CONFIRM_DELETE_MODAL_ID-input-container"
            classes = setOf("is-hidden")

            label {
                htmlFor = "$CONFIRM_DELETE_MODAL_ID-input"
                id = "$CONFIRM_DELETE_MODAL_ID-input-label"
            }

            input {
                type = InputType.text
                id = "$CONFIRM_DELETE_MODAL_ID-input"
                attributes["autocomplete"] = "off"
                attributes["oninput"] = "window.validateDeleteConfirmation()"
            }

            p {
                id = "$CONFIRM_DELETE_MODAL_ID-validation-error"
                classes = setOf("modal__error", "is-hidden")
                +"Text does not match"
            }
        }

        modalActions {
            secondaryButton {
                type = ButtonType.button
                attributes["onclick"] = "window.closeDeleteConfirmModal()"
                +"Cancel"
            }
            dangerButton {
                id = "$CONFIRM_DELETE_MODAL_ID-confirm-btn"
                type = ButtonType.button
                disabled = true
                attributes["onclick"] = "window.executeDeleteConfirmation()"
                +"Delete"
            }
        }
    }
}
