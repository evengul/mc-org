package app.mcorg.presentation.templated.dsl

/**
 * One choice of a select field: the stored [value] and the [label] a player reads. The idea
 * schemas declare their sub-type and style choices with it.
 */
data class SearchableSelectOption<T>(
    val value: T,
    val label: String,
)
