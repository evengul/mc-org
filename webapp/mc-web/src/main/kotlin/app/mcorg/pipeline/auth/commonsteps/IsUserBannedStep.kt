package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure

/**
 * Whether a user is globally banned: the one ban lookup, shared by the HTML app's `BannedPlugin`
 * and the `/api/v1` gates (`ApiBearerAuthPlugin`, `ApiReporterAuthPlugin`), behind the shared
 * [CacheManager.bannedUsers] cache.
 *
 * Only an answer is cached. A failure is returned as-is, and every caller fails closed on it
 * (MCO-275).
 */
object IsUserBannedStep : Step<Int, AppFailure.DatabaseError, Boolean> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Boolean> {
        CacheManager.bannedUsers.getIfPresent(input)?.let { return Result.success(it) }
        val result = DatabaseSteps.query<Int, Boolean>(
            sql = SafeSQL.select("SELECT 1 FROM global_user_roles WHERE user_id = ? AND role = 'banned'"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { it.next() },
        ).process(input)
        if (result is Result.Success) CacheManager.bannedUsers.put(input, result.value)
        return result
    }
}
