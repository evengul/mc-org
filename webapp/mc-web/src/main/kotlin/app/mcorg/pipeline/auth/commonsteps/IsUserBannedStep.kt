package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure

/**
 * Whether a user is globally banned: the one ban lookup, shared by the HTML app's `BannedPlugin`
 * and the `/api/v1` gates (`ApiBearerAuthPlugin`, `ApiReporterAuthPlugin`). It reads the same
 * cached row set as every other role check, [GetGlobalRolesStep].
 *
 * A failure is returned as-is, and every caller fails closed on it (MCO-275).
 */
object IsUserBannedStep : Step<Int, AppFailure.DatabaseError, Boolean> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Boolean> =
        GetGlobalRolesStep.process(input).map { it.banned }
}
