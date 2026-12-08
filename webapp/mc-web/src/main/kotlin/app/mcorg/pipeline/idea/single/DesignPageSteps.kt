package app.mcorg.pipeline.idea.single

import app.mcorg.domain.model.idea.VersionFit
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL

/** A world the design can go into, as the import panel's select lists it. */
data class ImportWorld(
    val id: Int,
    val name: String,
    val version: MinecraftVersion,
    /** How the design fits this world's version; the caller sets it, and leaves out OUTSIDE (MCO-454). */
    val fit: VersionFit = VersionFit.AS_PUBLISHED,
)

/**
 * The worlds a player runs (owner or admin, `world_role <= 10`); the caller keeps those on a
 * version the design works in. Signed-in only: a visitor's page has no world select (MCO-691), so this is kept apart from
 * what every reader loads.
 */
internal val GetImportWorldsStep = DatabaseSteps.query<Int, List<ImportWorld>>(
    sql = SafeSQL.select(
        """
        SELECT world.id, world.name, world.version
        FROM world
        JOIN world_members ON world.id = world_members.world_id
        WHERE world_members.user_id = ? AND world_members.world_role <= 10
        ORDER BY world.name
        """.trimIndent()
    ),
    parameterSetter = { statement, userId -> statement.setInt(1, userId) },
    resultMapper = { rs ->
        buildList {
            while (rs.next()) {
                // A version the parser can't read leaves that world out of the select rather than
                // failing every design page for its owner.
                val version = runCatching { MinecraftVersion.fromString(rs.getString("version")) }.getOrNull() ?: continue
                add(ImportWorld(rs.getInt("id"), rs.getString("name"), version))
            }
        }
    },
)

/** Projects imported from a design, for Delete design's sentence. They stay when it goes. */
internal val CountImportedProjectsStep = DatabaseSteps.query<Int, Int>(
    sql = SafeSQL.select("SELECT COUNT(*) FROM projects WHERE project_idea_id = ?"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 },
)

/** Comments on a design, for the Comments summary after one is posted or deleted. */
internal val CountIdeaCommentsStep = DatabaseSteps.query<Int, Int>(
    sql = SafeSQL.select("SELECT COUNT(*) FROM idea_comments WHERE idea_id = ?"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 },
)
