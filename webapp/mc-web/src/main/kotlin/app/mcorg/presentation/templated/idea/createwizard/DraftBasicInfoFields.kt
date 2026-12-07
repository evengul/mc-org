package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.presentation.templated.dsl.fieldError
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.select
import kotlinx.html.textArea

/**
 * A refused save's message for each field, keyed by parameter name (board F4). Empty on a form
 * that has not been refused.
 */
typealias FieldMessages = Map<String, String>

/**
 * Short labels. `toPrettyEnumName()` yields "Technical Understanding Recommended", and this enum
 * is two axes in one — how far into the game you are, and how much redstone knowledge it takes —
 * so the labels say which axis each option is on.
 */
private fun IdeaDifficulty.shortLabel(): String = when (this) {
    IdeaDifficulty.START_OF_GAME -> "Start of game"
    IdeaDifficulty.MID_GAME -> "Mid game"
    IdeaDifficulty.END_GAME -> "End game"
    IdeaDifficulty.TECHNICAL_UNDERSTANDING_RECOMMENDED -> "Technical (recommended)"
    IdeaDifficulty.TECHNICAL_UNDERSTANDING_REQUIRED -> "Technical (required)"
}

/** The name, always visible and one of the two answers a save needs. */
fun FlowContent.draftNameField(data: DesignFormData, messages: FieldMessages = emptyMap()) {
    div("form-group") {
        label("form-label") {
            htmlFor = "draft-name"
            +"Name"
        }
        input(classes = "form-control") {
            id = "draft-name"
            name = "name"
            type = InputType.text
            required = true
            minLength = "3"
            maxLength = "100"
            placeholder = "High-speed sugar cane farm"
            value = data.name ?: ""
            if (messages.containsKey("name")) attributes["aria-invalid"] = "true"
        }
        fieldError("name", messages["name"])
    }
}

/**
 * Optional, with no minimum length: a private design is allowed to be a name and a category.
 */
fun FlowContent.draftDescriptionField(data: DesignFormData, messages: FieldMessages = emptyMap()) {
    div("form-group") {
        label("form-label") {
            htmlFor = "draft-description"
            +"Description"
        }
        textArea(classes = "form-control") {
            id = "draft-description"
            name = "description"
            rows = "4"
            maxLength = "5000"
            placeholder = "How it works, and anything you'd want to remember later"
            +(data.description ?: "")
        }
        fieldError("description", messages["description"])
    }
}

/**
 * Optional (MCO-447), so a select whose first option is "Not set": unlike a radio group, it can be
 * returned to no answer (board F7).
 */
fun FlowContent.draftDifficultyField(data: DesignFormData, messages: FieldMessages = emptyMap()) {
    div("form-group") {
        label("form-label") {
            htmlFor = "draft-difficulty"
            +"Difficulty (optional)"
        }
        select("form-control") {
            id = "draft-difficulty"
            name = "difficulty"
            option {
                value = ""
                selected = data.difficulty == null
                +"Not set"
            }
            IdeaDifficulty.entries.forEach { difficulty ->
                option {
                    value = difficulty.name
                    selected = data.difficulty == difficulty
                    +difficulty.shortLabel()
                }
            }
        }
        fieldError("difficulty", messages["difficulty"])
    }
}
