package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure

/** The parts of a session's claims that live in the database, besides roles. */
data class SessionProfile(val uuid: String, val minecraftUsername: String)

/**
 * Re-reads a user's Minecraft identity when a session is re-minted (MCO-638), so a 30-day session
 * does not carry a 30-day-old username. Null when the user no longer exists.
 *
 * The display name is the Minecraft username: sign-in sets both from it, and nothing changes one
 * without the other.
 */
object GetSessionProfileStep : Step<Int, AppFailure.DatabaseError, SessionProfile?> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, SessionProfile?> =
        DatabaseSteps.query<Int, SessionProfile?>(
            sql = SafeSQL.select("SELECT uuid, username FROM minecraft_profiles WHERE user_id = ?"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { rs -> if (rs.next()) SessionProfile(rs.getString("uuid"), rs.getString("username")) else null },
        ).process(input)
}
