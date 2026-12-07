package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.idea.Author

/** The names a credit carries, in order. Empty for [Author.Unknown]. */
val Author.creditNames: List<String>
    get() = when (this) {
        is Author.SingleAuthor -> listOf(name)
        is Author.Team -> members.sortedBy { it.order }.map { it.name }
        is Author.TeamAuthor -> listOf(name)
        Author.Unknown -> emptyList()
    }

/**
 * How a design's credit reads inside a line: "by Mossbottom", or "author unknown".
 *
 * "Unknown" never follows "by", so it never reads as somebody's name (MCO-453). Use
 * [creditAtLineStart] where the credit opens a line.
 */
fun Author.creditPhrase(): String = when (this) {
    Author.Unknown -> "author unknown"
    else -> "by ${creditNames.joinToString(", ")}"
}

/** [creditPhrase] where it opens a line: "Author unknown · 18 Aug 2026". */
fun Author.creditAtLineStart(): String = when (this) {
    Author.Unknown -> "Author unknown"
    else -> creditPhrase()
}
