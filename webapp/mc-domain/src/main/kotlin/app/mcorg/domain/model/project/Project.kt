package app.mcorg.domain.model.project

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.minecraft.MinecraftLocation
import java.time.ZonedDateTime

data class Project(
    val id: Int,
    val worldId: Int,
    val name: String,
    val description: String,
    val state: ProjectState,
    val location: MinecraftLocation?,
    val tasksTotal: Int,
    val tasksCompleted: Int,
    val importedFromIdea: ImportedIdea? = null,
    /**
     * Why and when the project last stopped supplying (MCO-541). Written on entering
     * DECOMMISSIONED and kept afterwards as history, so read them only while [state] is
     * DECOMMISSIONED.
     */
    val decommissionReason: String? = null,
    val decommissionedAt: ZonedDateTime? = null,
    /** When the project first reached DONE: the header's "Done since" (MCO-735). Kept through decommissioning. */
    val completedAt: ZonedDateTime? = null,
    /** Anything collected or any task done: what turns an open project from planned to building (MCO-579). */
    val started: Boolean = false,
    /** How many of the project's tasks come before the Gathering block in its plan (MCO-736). */
    val gatheringPosition: Int = 0,
    /** What the player last said "Not yet" to on the Ready to mark done offer; the offer is hidden while it still matches (MCO-737). */
    val readyDismissedSignature: String? = null,
    val createdAt: ZonedDateTime,
    val updatedAt: ZonedDateTime
) {
    val phase: ProjectPhase get() = ProjectPhase.of(state, started)
}

/**
 * The idea a project was imported from. Carries what the idea route checks before it opens an idea,
 * because the project is seen by its whole world while the idea may be visible only to whoever
 * imported it: [visibility] and [createdBy] for [IdeaVisibility.isVisibleTo], and [isActive], since
 * an idea reverted to a draft for editing answers 404 to everyone until it is published again.
 */
data class ImportedIdea(
    val id: Int,
    val name: String,
    val visibility: IdeaVisibility,
    val createdBy: Int,
    val isActive: Boolean,
    /** Whether the design is shared with this project's world (MCO-774), which lets its members open it. */
    val sharedWithWorld: Boolean,
)
