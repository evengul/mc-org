package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure

/**
 * A user's rows in `global_user_roles`, as the role checks read them.
 *
 * [active] holds the roles in force: active and not expired, the predicate sign-in has always
 * used. [banned] is any `banned` row at all, active or not, because that is what the ban check
 * has always read; the two predicates differ, and this keeps both as they were.
 */
data class GlobalRoles(val active: List<String>, val banned: Boolean) {
    /** The roles as the session's `roles` claim spells them: [active], with `banned` when [banned]. */
    fun asClaim(): List<String> = if (banned && "banned" !in active) active + "banned" else active
}

/**
 * Whether a user holds which global roles: the one lookup behind every role check in the HTML app
 * and the ban checks of `/api/v1`, behind [CacheManager.globalRoles] (MCO-638).
 *
 * The session token's `roles` claim is not authority: a token lives up to 30 days, so `AuthPlugin`
 * replaces the claim with this answer on every request. Only an answer is cached; a failure is
 * returned as-is and every caller fails closed on it (MCO-275).
 */
object GetGlobalRolesStep : Step<Int, AppFailure.DatabaseError, GlobalRoles> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, GlobalRoles> {
        CacheManager.globalRoles.getIfPresent(input)?.let { return Result.success(it) }
        val result = DatabaseSteps.query<Int, GlobalRoles>(
            sql = SafeSQL.select(
                """
                SELECT role, is_active AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP) AS in_force
                FROM global_user_roles
                WHERE user_id = ?
                """.trimIndent()
            ),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { rs ->
                val active = mutableListOf<String>()
                var banned = false
                while (rs.next()) {
                    val role = rs.getString("role")
                    if (role == "banned") banned = true
                    if (rs.getBoolean("in_force")) active += role
                }
                GlobalRoles(active.distinct(), banned)
            },
        ).process(input)
        if (result is Result.Success) CacheManager.globalRoles.put(input, result.value)
        return result
    }
}
