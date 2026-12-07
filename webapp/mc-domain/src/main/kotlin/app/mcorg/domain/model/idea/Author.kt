package app.mcorg.domain.model.idea

import kotlinx.serialization.Serializable

/**
 * Who made a design — not who put it into Seam, which is `ideas.created_by`.
 *
 * There is deliberately no `name` on the interface: [Unknown] has none, and giving it one would
 * store the word "Unknown" as if it were a person (MCO-453). How each case reads is the web
 * layer's decision.
 */
@Serializable
sealed interface Author {

    @Serializable
    data class SingleAuthor(val name: String) : Author

    @Serializable
    data class Team(val members: List<TeamAuthor>) : Author

    @Serializable
    data class TeamAuthor(
        val name: String,
        val order: Int,
        val role: String,
        val contributions: List<String>
    ) : Author

    /**
     * Nobody knows who made it, as a deliberate answer. Usually paired with a reference link that
     * says where the design came from; the credit can be added later by editing.
     */
    @Serializable
    data object Unknown : Author
}
