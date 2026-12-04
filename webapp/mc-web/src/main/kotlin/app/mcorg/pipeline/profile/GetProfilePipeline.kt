package app.mcorg.pipeline.profile

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.domain.model.user.Role
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.profile.ProfileWorld
import app.mcorg.presentation.templated.profile.profilePage
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*

suspend fun ApplicationCall.handleGetProfile() {
    val user = getUser()
    handlePipeline(
        onSuccess = { worlds: List<ProfileWorld> -> respondHtml(profilePage(user, worlds)) }
    ) {
        GetProfileWorldsStep.run(user.id)
    }
}

/**
 * The worlds the player is in, with what the profile lists beside each (MCO-734) and whether anyone
 * else can still open it, for the danger zone's sentence (MCO-730). "Anyone else" is judged as the delete itself judges it
 * (`DeleteAccountPipeline`): another member who is not banned. A world the player is banned from
 * is not listed: they cannot open it, and deleting the account does not touch it.
 */
internal val GetProfileWorldsStep = DatabaseSteps.query<Int, List<ProfileWorld>>(
    SafeSQL.select(
        """
        SELECT w.id, w.name, mine.world_role,
               (SELECT COUNT(*) FROM projects p WHERE p.world_id = w.id) AS project_count,
               (SELECT COUNT(*) FROM world_members m WHERE m.world_id = w.id AND m.world_role < ?) AS member_count,
               EXISTS (
                   SELECT 1 FROM world_members other
                   WHERE other.world_id = w.id AND other.user_id <> ? AND other.world_role < ?
               ) AS shared
        FROM world w
        JOIN world_members mine ON mine.world_id = w.id
        WHERE mine.user_id = ? AND mine.world_role < ?
        ORDER BY w.name
        """.trimIndent()
    ),
    parameterSetter = { statement, userId ->
        statement.setInt(1, Role.BANNED.level)
        statement.setInt(2, userId)
        statement.setInt(3, Role.BANNED.level)
        statement.setInt(4, userId)
        statement.setInt(5, Role.BANNED.level)
    },
    resultMapper = { rs ->
        buildList { while (rs.next()) add(
                ProfileWorld(
                    id = rs.getInt("id"),
                    name = rs.getString("name"),
                    projectCount = rs.getInt("project_count"),
                    memberCount = rs.getInt("member_count"),
                    role = Role.entries.first { it.level == rs.getInt("world_role") },
                    hasOtherMembers = rs.getBoolean("shared"),
                )
            ) }
    },
)
