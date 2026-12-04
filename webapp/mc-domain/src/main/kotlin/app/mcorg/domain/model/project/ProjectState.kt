package app.mcorg.domain.model.project

/**
 * What only the player knows about a project (MCO-579). Whether an open project is *planned* or
 * *building* is not stored: it is derived from progress, see [ProjectPhase].
 */
enum class ProjectState {
    /** Not finished, not parked and not shelved: planned until something is collected or ticked, then building. */
    OPEN,
    PAUSED,
    DONE,

    /** Left off the roadmap: what Cancelled and Archived both meant. */
    SHELVED,

    /**
     * Built, worked, and no longer supplies anything — the base moved, or a version upgrade
     * broke the farm (MCO-541). Not a failure and not a mistake, which is what separates it
     * from SHELVED; and it can only be reached from DONE, so it always means "this was built".
     * Coming back online is a return to DONE, not a re-import.
     */
    DECOMMISSIONED;

    val isTerminal: Boolean
        get() = this == DONE || this == SHELVED || this == DECOMMISSIONED

    fun allowedTransitions(): Set<ProjectState> = when (this) {
        OPEN -> setOf(PAUSED, DONE, SHELVED)
        PAUSED -> setOf(OPEN, SHELVED)
        DONE -> setOf(OPEN, SHELVED, DECOMMISSIONED)
        SHELVED -> setOf(OPEN)
        DECOMMISSIONED -> setOf(DONE, SHELVED)
    }

    fun canTransitionTo(target: ProjectState): Boolean = target in allowedTransitions()
}

/**
 * What a project reads as: its [ProjectState] with OPEN split by progress. The one place that
 * decides planned versus building, so no surface keeps its own rule (MCO-579).
 */
enum class ProjectPhase {
    PLANNED,
    BUILDING,
    PAUSED,
    DONE,
    DECOMMISSIONED,
    SHELVED;

    companion object {
        /** [started]: anything collected, or any task done. */
        fun of(state: ProjectState, started: Boolean): ProjectPhase = when (state) {
            ProjectState.OPEN -> if (started) BUILDING else PLANNED
            ProjectState.PAUSED -> PAUSED
            ProjectState.DONE -> DONE
            ProjectState.SHELVED -> SHELVED
            ProjectState.DECOMMISSIONED -> DECOMMISSIONED
        }
    }
}
