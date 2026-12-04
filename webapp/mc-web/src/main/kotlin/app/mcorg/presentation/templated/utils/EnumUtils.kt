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

/** An enum as a label: sentence case, "MID_GAME" as "Mid game". Never the raw name (MCO-616). */
fun <T : Enum<*>> T?.toPrettyEnumName(): String =
    this?.name?.replace('_', ' ')?.lowercase()?.replaceFirstChar { it.uppercase() } ?: ""