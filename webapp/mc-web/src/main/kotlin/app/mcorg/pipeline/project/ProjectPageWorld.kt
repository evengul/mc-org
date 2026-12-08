package app.mcorg.pipeline.project

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL

/**
 * Every column of the `world` row that the project page and its plan derivation read (MCO-814).
 *
 * Before this the page read the row six times, one column each: the version three times (the
 * derivation, renewability, the design suggestions), the wood species, the name and the
 * farm-scale threshold. Null when there is no such row.
 */
data class ProjectPageWorld(
    val name: String,
    val version: String?,
    val woodSpecies: String?,
    val farmScaleThreshold: Int,
)

val GetProjectPageWorldStep = DatabaseSteps.query<Int, ProjectPageWorld?>(
    sql = SafeSQL.select("SELECT name, version, preferred_wood_species, farm_scale_threshold FROM world WHERE id = ?"),
    parameterSetter = { statement, worldId -> statement.setInt(1, worldId) },
    resultMapper = { rs ->
        if (rs.next()) {
            ProjectPageWorld(
                name = rs.getString("name"),
                version = rs.getString("version"),
                woodSpecies = rs.getString("preferred_wood_species"),
                farmScaleThreshold = rs.getInt("farm_scale_threshold"),
            )
        } else {
            null
        }
    },
)
