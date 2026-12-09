package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.pipeline.idea.form.CREDIT_NAMES_MAX
import app.mcorg.pipeline.idea.form.CREDIT_ROLE_MAX
import app.mcorg.pipeline.idea.form.DESIGN_CREDIT_PARAM
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.p
import kotlinx.html.stream.createHTML

/** Stands in for a row's index inside `#design-credit-template` (its `data-credit-index-token`), replaced when a row is added. */
private const val CREDIT_INDEX_TOKEN = "__CREDIT__"

const val DESIGN_CREDITS_ID = "design-credits"
const val DESIGN_CREDIT_ROWS_ID = "design-credit-rows"

/**
 * Credits (MCO-837): who did which part, under "Who made it". One row per role, as the post lists
 * them, with the names in its order. Names left empty mean nobody knows who did it, the same as
 * typing "Unknown", which is never kept as a name (MCO-453).
 *
 * No rows on a design without credits, so it reads as before; rows are added from a template, as
 * Works in's are.
 */
fun FlowContent.draftCreditFields(credits: List<DesignCredit>, messages: FieldMessages = emptyMap()) {
    fieldSet("credit design-credits") {
        id = DESIGN_CREDITS_ID
        legend("credit__legend") { +"Credits" }
        p("form-help-text") {
            +"Anyone else the post credits, by what they did: \"Inspiration: Ilmango\". Leave the names empty when they're unknown."
        }
        div("design-credits__rows") {
            id = DESIGN_CREDIT_ROWS_ID
            credits.forEachIndexed { index, credit -> creditRow(index.toString(), credit, messages) }
        }
        formTemplate(
            mapOf("id" to "design-credit-template", "data-credit-index-token" to CREDIT_INDEX_TOKEN),
            createHTML().div { creditRow(CREDIT_INDEX_TOKEN, DesignCredit(""), emptyMap()) },
        )
        ghostButton(small = true, classes = "design-credits__add") {
            type = ButtonType.button
            attributes["data-credit-add"] = ""
            +"+ Add a credit"
        }
    }
}

private fun FlowContent.creditRow(index: String, credit: DesignCredit, messages: FieldMessages) {
    val field = "$DESIGN_CREDIT_PARAM[$index]"
    div("design-credit") {
        attributes["data-credit-index"] = index
        label("design-credit__field") {
            +"Role"
            input(type = InputType.text, classes = "form-control") {
                name = "$field[role]"
                value = credit.role
                maxLength = CREDIT_ROLE_MAX.toString()
                placeholder = "Shulker box crafter"
            }
        }
        label("design-credit__field") {
            +"Names"
            input(type = InputType.text, classes = "form-control") {
                name = "$field[names]"
                value = credit.names.joinToString(", ")
                maxLength = CREDIT_NAMES_MAX.toString()
                placeholder = "Unknown"
            }
        }
        ghostButton(small = true, classes = "design-credit__remove") {
            type = ButtonType.button
            attributes["data-remove-closest"] = ".design-credit"
            +"Remove"
        }
        fieldError("$field[role]", messages["$field[role]"])
    }
}
