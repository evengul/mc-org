package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.failure.userMessage
import app.mcorg.pipeline.idea.form.DESIGN_CREDIT_PARAM
import app.mcorg.pipeline.idea.schematics.DESIGN_FILE_PARAM
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import java.util.Locale

/**
 * How a refused save reads on the design form (board F4, MCO-645): a short message at the field,
 * and a sentence in the "Couldn't save." callout that links to it.
 *
 * Player copy. The generic [userMessage] builds labels from parameter names and lists enum values
 * ("Category must be one of: FARM, STORAGE…"), which is right for an API and wrong for a form; the
 * cases a person can reach from this form are worded here, and anything else falls back to it.
 */
internal data class DesignFormMessage(val atField: String, val inCallout: String)

internal fun ValidationFailure.designFormMessage(): DesignFormMessage {
    val field = parameterName
    return when {
        field == "name" -> when (this) {
            is ValidationFailure.MissingParameter -> DesignFormMessage("Give it a name.", "The name is missing.")
            is ValidationFailure.InvalidLength -> if (maxLength != null && minLength == null) {
                DesignFormMessage("At most $maxLength characters.", "The name is too long.")
            } else {
                DesignFormMessage("At least ${minLength ?: 3} characters.", "The name is too short.")
            }
            else -> DesignFormMessage(userMessage(), userMessage())
        }
        field == "category" -> DesignFormMessage("Pick a category.", "The category is missing.")
        field == "description" -> DesignFormMessage(
            "At most ${"%,d".format(Locale.ROOT, (this as? ValidationFailure.InvalidLength)?.maxLength ?: 5000)} characters.",
            "The description is too long.",
        )
        field == "difficulty" -> DesignFormMessage("Pick one of the listed difficulties.", "The difficulty isn't one of the options.")
        field.startsWith("categoryData.") || field.startsWith("categoryData[") -> {
            val label = categoryFieldLabel(field)
            when (this) {
                is ValidationFailure.InvalidValue -> DesignFormMessage("Pick one of the options.", "$label isn't one of the options.")
                is ValidationFailure.CustomValidation -> DesignFormMessage(message, message)
                else -> DesignFormMessage("Check this value.", "$label has a value Seam can't use.")
            }
        }
        field.startsWith("versionRange[") && this is ValidationFailure.CustomValidation ->
            DesignFormMessage(message, "Works in: ${message.replaceFirstChar { it.lowercase() }}")
        field.startsWith("$DESIGN_CREDIT_PARAM[") && this is ValidationFailure.CustomValidation ->
            DesignFormMessage(message, "Credits: ${message.replaceFirstChar { it.lowercase() }}")
        this is ValidationFailure.InvalidValue -> DesignFormMessage("Pick one of the options.", "${fieldName(field)} isn't one of the options.")
        else -> userMessage().let { DesignFormMessage(it, it) }
    }
}

/** Where the callout's link for [field] goes: the field's own input where it has one, the form otherwise. */
internal fun designFormAnchor(field: String): String = when (field) {
    "name" -> "draft-name"
    "category" -> "draft-category"
    "description" -> "draft-description"
    "difficulty" -> "draft-difficulty"
    SOURCE_PARAM -> DESIGN_SOURCE_INPUT_ID
    DESIGN_FILE_PARAM -> DESIGN_FILES_ID
    "worksIn" -> "draft-works-in"
    else -> when {
        field.startsWith("versionRange[") -> "draft-works-in"
        field.startsWith("$DESIGN_CREDIT_PARAM[") -> DESIGN_CREDITS_ID
        else -> DESIGN_FORM_ID
    }
}

/** "categoryData.storageType" as "Storage type". */
private fun categoryFieldLabel(field: String): String =
    fieldName(field.removePrefix("categoryData.").removePrefix("categoryData[").substringBefore(']').substringBefore('.'))

private fun fieldName(key: String): String =
    key.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replace(Regex("[_\\-\\[\\]]+"), " ").trim()
        .lowercase().replaceFirstChar { it.uppercase() }
