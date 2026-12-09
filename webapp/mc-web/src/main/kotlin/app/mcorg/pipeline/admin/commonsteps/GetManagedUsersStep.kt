package app.mcorg.pipeline.admin.commonsteps

import app.mcorg.domain.model.admin.ManagedUser
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import java.sql.ResultSet
import java.time.ZoneOffset

data class GetManagedUsersInput(
    val query: String = "",
    val page: Int = 1,
    val pageSize: Int = 10
)

/**
 * `roles` holds the roles in force and `banned` any ban row: the two predicates `GetGlobalRolesStep`
 * reads, so the admin page cannot call someone a reviewer whom the role checks would refuse. The
 * single-user query below repeats the columns; keep the two in step.
 */
val GetManagedUsersStep = DatabaseSteps.query<GetManagedUsersInput, List<ManagedUser>>(
    SafeSQL.select("""
                SELECT users.id as id, minecraft_profiles.username as minecraft_username,
                       minecraft_profiles.created_at as joined_at, minecraft_profiles.last_login as last_seen,
                       COALESCE((
                           SELECT array_agg(DISTINCT r.role) FROM global_user_roles r
                           WHERE r.user_id = users.id AND r.is_active
                             AND (r.expires_at IS NULL OR r.expires_at > CURRENT_TIMESTAMP)
                       ), '{}') AS roles,
                       EXISTS (SELECT 1 FROM global_user_roles b WHERE b.user_id = users.id AND b.role = 'banned') AS banned
                FROM users
                JOIN minecraft_profiles on users.id = minecraft_profiles.user_id
                WHERE ? = '' OR LOWER(minecraft_profiles.username) LIKE '%' || ? || '%'
                ORDER BY minecraft_profiles.username DESC 
                LIMIT ? OFFSET ?
            """.trimIndent()),
    parameterSetter = { statement, (query, page, pageSize) ->
        val normalizedQuery = query.trim().lowercase()
        val offset = (page - 1) * pageSize

        statement.setString(1, normalizedQuery)
        statement.setString(2, normalizedQuery)
        statement.setInt(3, pageSize)
        statement.setInt(4, offset)
    },
    resultMapper = { rs -> buildList { while (rs.next()) add(rs.toManagedUser()) } }
)

/** One user's admin row, after a change to it. No row is a user who does not exist. */
val GetManagedUserStep = DatabaseSteps.query<Int, ManagedUser?>(
    SafeSQL.select("""
                SELECT users.id as id, minecraft_profiles.username as minecraft_username,
                       minecraft_profiles.created_at as joined_at, minecraft_profiles.last_login as last_seen,
                       COALESCE((
                           SELECT array_agg(DISTINCT r.role) FROM global_user_roles r
                           WHERE r.user_id = users.id AND r.is_active
                             AND (r.expires_at IS NULL OR r.expires_at > CURRENT_TIMESTAMP)
                       ), '{}') AS roles,
                       EXISTS (SELECT 1 FROM global_user_roles b WHERE b.user_id = users.id AND b.role = 'banned') AS banned
                FROM users
                JOIN minecraft_profiles on users.id = minecraft_profiles.user_id
                WHERE users.id = ?
            """.trimIndent()),
    parameterSetter = { statement, userId -> statement.setInt(1, userId) },
    resultMapper = { rs -> if (rs.next()) rs.toManagedUser() else null }
)

private fun ResultSet.toManagedUser(): ManagedUser {
    @Suppress("UNCHECKED_CAST")
    val roles = (getArray("roles").array as Array<String>).toSet()
    return ManagedUser(
        id = getInt("id"),
        displayName = getString("minecraft_username"),
        minecraftUsername = getString("minecraft_username"),
        roles = roles,
        banned = getBoolean("banned"),
        joinedAt = getTimestamp("joined_at").toInstant().atZone(ZoneOffset.UTC),
        lastSeen = getTimestamp("last_seen")?.toInstant()?.atZone(ZoneOffset.UTC),
    )
}
