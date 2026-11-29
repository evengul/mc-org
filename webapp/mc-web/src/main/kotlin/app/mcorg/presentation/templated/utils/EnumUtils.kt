package app.mcorg.presentation.templated.utils

import app.mcorg.domain.model.idea.IdeaCategory

/**
 * A category as a chip or a filter shows it: sentence case, except TNT, which is an acronym
 * and reads wrong through [toPrettyEnumName] ("Tnt").
 */
fun IdeaCategory?.label(): String = when (this) {
    null -> ""
    IdeaCategory.TNT -> "TNT"
    else -> name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
}

fun <T : Enum<*>> T?.toPrettyEnumName(): String {
    return this?.name?.split('_')?.joinToString(" ") { word ->
        word.lowercase().replaceFirstChar { it.uppercase() }
    } ?: ""
}