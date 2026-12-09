package app.mcorg.presentation.templated.idea.createwizard

import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.legend
import kotlinx.html.fieldSet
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
        // The design page renders a small Markdown subset (MCO-839); one line says what it is.
        p("form-help-text") { +"Lists, **bold**, *italic*, ## headings and links work." }
        fieldError("description", messages["description"])
    }
}

/**
 * What it dupes (MCO-484, board D1): two boxes, both empty on a new design. Empty means it dupes
 * nothing, so there is no third "not said" answer for a world's setting to trip over.
 */
fun FlowContent.draftDupingFields(data: DesignFormData) {
    fieldSet("form-group design-duping") {
        id = "draft-duping"
        legend("form-label") { +"Duping" }
        dupingBox("dupesTnt", "It dupes TNT", "Flying machines, world eaters and tunnel bores that copy TNT", data.dupesTnt)
        dupingBox("dupesBlocks", "It dupes other blocks", "Sand, gravel, rails, carpets and the like", data.dupesBlocks)
        p("form-help-text") { +"Leave both empty if it dupes nothing. Worlds can leave dupers out of their suggestions." }
    }
}

private fun FlowContent.dupingBox(field: String, text: String, detail: String, checked: Boolean) {
    label("design-duping__choice") {
        input(type = InputType.checkBox, name = field) {
            id = "draft-$field"
            this.checked = checked
        }
        span("design-duping__text") {
            span { +text }
            span("design-duping__detail") { +detail }
        }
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
