package app.mcorg.pipeline.profile

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.domain.model.user.Role
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.AccountWorld
import app.mcorg.presentation.templated.profile.profilePage
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*

suspend fun ApplicationCall.handleGetProfile() {
    val user = getUser()
    handlePipeline(
        onSuccess = { worlds: List<AccountWorld> -> respondHtml(profilePage(user, worlds)) }
    ) {
        GetAccountWorldsStep.run(user.id)
    }
}

/**
 * The worlds the account would leave, each with whether anyone else can still open it, for the
 * danger zone's sentence (MCO-730). "Anyone else" is judged as the delete itself judges it
 * (`DeleteAccountPipeline`): another member who is not banned.
 */
internal val GetAccountWorldsStep = DatabaseSteps.query<Int, List<AccountWorld>>(
    SafeSQL.select(
        """
        SELECT w.name,
               EXISTS (
                   SELECT 1 FROM world_members other
                   WHERE other.world_id = w.id AND other.user_id <> ? AND other.world_role < ?
               ) AS shared
        FROM world w
        JOIN world_members mine ON mine.world_id = w.id
        WHERE mine.user_id = ?
        ORDER BY w.name
        """.trimIndent()
    ),
    parameterSetter = { statement, userId ->
        statement.setInt(1, userId)
        statement.setInt(2, Role.BANNED.level)
        statement.setInt(3, userId)
    },
    resultMapper = { rs ->
        buildList { while (rs.next()) add(AccountWorld(rs.getString("name"), rs.getBoolean("shared"))) }
    },
)
