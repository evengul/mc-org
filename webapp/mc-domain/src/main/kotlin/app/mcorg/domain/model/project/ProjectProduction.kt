package app.mcorg.domain.model.project

data class ProjectProduction(
    val id: Int,
    val projectId: Int,
    val itemId: String,
    val name: String,
    val ratePerHour: Int,
    /** The runtime mode this rate belongs to, or null on a project without modes (MCO-413). */
    val modeId: Int? = null,
)

/**
 * One way a built farm can be run — copied from the idea's runtime modes at import (MCO-413).
 *
 * Every mode's productions supply the world once the farm is Done (MCO-588): a runtime mode is a
 * lever the player pulls in game, which Seam cannot see, so it does not track which one is pulled.
 * A project recorded by hand has no modes, only its one list.
 */
data class ProjectProductionMode(
    val id: Int,
    val projectId: Int,
    val name: String,
    val position: Int,
)

/**
 * Something a built farm eats per hour while it runs (MCO-452), copied from the design's mode at
 * import.
 *
 * Its own type rather than a [ProjectProduction] with a flag, so nothing that takes what a farm
 * makes can be handed what it uses: no supply, plan or roadmap reader sees these.
 */
data class ProjectProductionUse(
    val id: Int,
    val projectId: Int,
    val itemId: String,
    val name: String,
    /** Items per hour, or null for "uses this, not measured". Never 0 for unknown. */
    val ratePerHour: Int?,
    /** The runtime mode it belongs to, or null on a project without modes. */
    val modeId: Int? = null,
)
