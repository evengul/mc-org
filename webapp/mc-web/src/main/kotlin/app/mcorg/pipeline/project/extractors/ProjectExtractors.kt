package app.mcorg.pipeline.project.extractors

import app.mcorg.domain.idea.ideaVisibilityOf
import app.mcorg.domain.model.minecraft.Dimension
import app.mcorg.domain.model.minecraft.MinecraftLocation
import app.mcorg.domain.model.project.ImportedIdea
import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import java.sql.ResultSet
import java.time.ZoneOffset

/**
 * Reads the project location columns as an optional [MinecraftLocation].
 * The four `location_*` columns are written together (all set or all null),
 * so a null `location_dimension` means the project has no location yet.
 */
fun ResultSet.readNullableLocation(): MinecraftLocation? {
    val dimension = getString("location_dimension") ?: return null
    return MinecraftLocation(
        dimension = Dimension.valueOf(dimension),
        x = getInt("location_x"),
        y = getInt("location_y"),
        z = getInt("location_z")
    )
}

fun ResultSet.toProject() = Project(
    id = getInt("id"),
    worldId = getInt("world_id"),
    name = getString("name"),
    description = getString("description") ?: "",
    state = ProjectState.valueOf(getString("state")),
    location = readNullableLocation(),
    tasksTotal = getInt("tasks_total"),
    tasksCompleted = getInt("tasks_completed"),
    importedFromIdea = run {
        val ideaId = getInt("project_idea_id").takeIf { !wasNull() }
        val ideaName = getString("idea_name")
        if (ideaId != null && ideaName != null) {
            ImportedIdea(
                id = ideaId,
                name = ideaName,
                visibility = ideaVisibilityOf(getString("idea_visibility")),
                createdBy = getInt("idea_created_by"),
                isActive = getBoolean("idea_is_active"),
                sharedWithWorld = getBoolean("idea_shared_with_world"),
            )
        } else null
    },
    started = getBoolean("started"),
    gatheringPosition = getInt("gathering_position"),
    readyDismissedSignature = getString("ready_dismissed_signature"),
    decommissionReason = getString("decommission_reason"),
    decommissionedAt = getTimestamp("decommissioned_at")?.toInstant()?.atZone(ZoneOffset.UTC),
    completedAt = getTimestamp("completed_at")?.toInstant()?.atZone(ZoneOffset.UTC),
    createdAt = getTimestamp("created_at").toInstant().atZone(ZoneOffset.UTC),
    updatedAt = getTimestamp("updated_at").toInstant().atZone(ZoneOffset.UTC)
)