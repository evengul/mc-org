package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaDraft
import app.mcorg.pipeline.idea.draft.DraftData
import app.mcorg.pipeline.idea.validators.CreditAnswer
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.idea.creditNames
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

fun FlowContent.draftAuthorFields(draft: IdeaDraft, selfName: String) {
    val data = runCatching { json.decodeFromString(DraftData.serializer(), draft.data) }.getOrDefault(DraftData())
    creditFields(data.author, selfName)
}

/**
 * Which "Who made it" answer a stored credit stands for; null when it was never answered.
 *
 * A credit that starts with your own Minecraft name is "I did", with anyone after you as the
 * people you made it with.
 */
fun creditAnswerFor(author: Author?, selfName: String): CreditAnswer? = when (author) {
    null -> null
    Author.Unknown -> CreditAnswer.UNKNOWN
    else -> if (author.creditNames.firstOrNull() == selfName) CreditAnswer.SELF else CreditAnswer.OTHER
}

/**
 * "Who made it": one question with three answers, none picked on a new design (MCO-453).
 *
 * Each answer's own fields show only under it, by CSS on the checked radio, so switching answers
 * needs no round trip. Hidden fields still post; the server reads only the picked answer's.
 */
fun FlowContent.creditFields(author: Author?, selfName: String) {
    val answer = creditAnswerFor(author, selfName)
    val names = author?.creditNames.orEmpty()
    val otherNames = names.takeIf { answer == CreditAnswer.OTHER }.orEmpty().ifEmpty { listOf("") }
    val withNames = names.takeIf { answer == CreditAnswer.SELF }.orEmpty().drop(1)

    fieldSet("credit") {
        // The line under "I did" is exactly what will be printed, so it follows what is typed.
        attributes["hx-on:input"] = CREDITED_TO_SCRIPT

        legend("credit__legend") { +"Who made it" }

        creditChoice(CreditAnswer.SELF, answer) {
            span { +"I did" }
            span("form-help-text") {
                attributes["data-credited-to"] = selfName
                +"Credited to ${(listOf(selfName) + withNames).joinToString(", ")}"
            }
        }
        div("credit__with") {
            div("credit__name-list") {
                id = CREDIT_WITH_LIST_ID
                withNames.forEach { creditNameInput(it, CreditAnswer.WITH_NAMES_PARAM, inputId = null) }
            }
            addNameButton(CREDIT_WITH_LIST_ID, "?for=self")
        }

        creditChoice(CreditAnswer.OTHER, answer) { span { +"Someone else" } }
        div("credit__names") {
            label {
                htmlFor = "credit-name-0"
                +"Their name"
            }
            div("credit__name-list") {
                id = CREDIT_NAME_LIST_ID
                otherNames.forEachIndexed { index, name ->
                    creditNameInput(name, CreditAnswer.NAMES_PARAM, inputId = if (index == 0) "credit-name-0" else null)
                }
            }
            addNameButton(CREDIT_NAME_LIST_ID, "")
            fieldError(CreditAnswer.NAMES_PARAM)
        }

        creditChoice(CreditAnswer.UNKNOWN, answer, describedBy = UNKNOWN_HINT_ID) { span { +"I don't know who made it" } }
        p("form-help-text credit__unknown-hint") {
            id = UNKNOWN_HINT_ID
            +"It shows as author unknown. A reference link under About it says where it came from, and the credit can be added later."
        }

        fieldError(CreditAnswer.PARAM)
    }
}

const val CREDIT_NAME_LIST_ID = "credit-name-list"
const val CREDIT_WITH_LIST_ID = "credit-with-list"
private const val UNKNOWN_HINT_ID = "credit-unknown-hint"

private val CREDITED_TO_SCRIPT = """
    const line = this.querySelector('[data-credited-to]');
    const others = [...this.querySelectorAll('input[name="${CreditAnswer.WITH_NAMES_PARAM}"]')]
        .map(i => i.value.trim()).filter(Boolean);
    line.textContent = 'Credited to ' + [line.dataset.creditedTo, ...others].join(', ');
""".trimIndent()

private fun FlowContent.addNameButton(listId: String, query: String) {
    ghostButton(small = true) {
        type = ButtonType.button
        hxGet("/designs/create/credit-name-field$query")
        hxTarget("#$listId")
        hxSwap("beforeend")
        +"+ Add another name"
    }
}

/**
 * One more name, appended by "+ Add another name": a co-maker under "I did" when [withSelf],
 * otherwise one more of "Someone else"'s names.
 */
fun addedCreditNameFragment(withSelf: Boolean): String = createHTML().input {
    creditNameAttributes("", if (withSelf) CreditAnswer.WITH_NAMES_PARAM else CreditAnswer.NAMES_PARAM, inputId = null)
}

private fun FlowContent.creditNameInput(name: String, param: String, inputId: String?) {
    input { creditNameAttributes(name, param, inputId) }
}

private fun kotlinx.html.INPUT.creditNameAttributes(name: String, param: String, inputId: String?) {
    type = InputType.text
    classes = setOf("form-control")
    this.name = param
    value = name
    if (inputId != null) id = inputId else attributes["aria-label"] = "Another name"
}

private fun FlowContent.creditChoice(
    choice: CreditAnswer,
    picked: CreditAnswer?,
    describedBy: String? = null,
    text: FlowContent.() -> Unit,
) {
    label("filter-radio-label credit__choice") {
        input(type = InputType.radio) {
            classes = setOf("category-radio")
            name = CreditAnswer.PARAM
            value = choice.value
            checked = choice == picked
            describedBy?.let { attributes["aria-describedby"] = it }
        }
        span("credit__choice-text") { text() }
    }
}
