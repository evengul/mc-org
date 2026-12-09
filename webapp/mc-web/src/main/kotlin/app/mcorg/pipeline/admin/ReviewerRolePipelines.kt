package app.mcorg.pipeline.admin

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.user.IDEA_REVIEWER_ROLE
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.PipelineScope
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.admin.commonsteps.GetManagedUserStep
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxPartial
import app.mcorg.presentation.templated.admin.userCells
import app.mcorg.presentation.templated.admin.userRowId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import kotlinx.html.TR
import kotlinx.html.stream.createHTML
import kotlinx.html.visit

/**
 * A superadmin makes someone a design reviewer, or stops them being one (MCO-311), under
 * `AdminPlugin`. The first path in the app that writes `global_user_roles`.
 *
 * Granting twice is a no-op: the unique index on (user_id, role) WHERE is_active is the conflict
 * target. Revoking deactivates the row rather than deleting it, so `granted_by`/`granted_at` stay
 * as a record. Either way the user's cached roles are dropped, so the change counts from their
 * next request rather than after the cache's TTL.
 */
suspend fun ApplicationCall.handleGrantReviewerRole() {
    val grantedBy = getUser().id
    respondWithUserRow { userId -> GrantReviewerRoleStep.run(userId to grantedBy) }
}

suspend fun ApplicationCall.handleRevokeReviewerRole() =
    respondWithUserRow { userId -> RevokeReviewerRoleStep.run(userId) }

private suspend fun ApplicationCall.respondWithUserRow(
    change: suspend PipelineScope<AppFailure>.(Int) -> Unit,
) {
    val userId = parameters["userId"]?.toIntOrNull()
    handlePipeline(onSuccess = { user ->
        respondHtml(createHTML().hxPartial(target = "#${userRowId(user.id)}", swap = "outerHTML") {
            TR(mapOf("id" to userRowId(user.id)), consumer).visit { userCells(user) }
        })
    }) {
        val id = userId ?: Result.failure(AppFailure.DatabaseError.NotFound).bind()
        val before = GetManagedUserStep.run(id) ?: Result.failure(AppFailure.DatabaseError.NotFound).bind()
        change(before.id)
        CacheManager.onGlobalRolesChanged(before.id)
        GetManagedUserStep.run(before.id) ?: Result.failure(AppFailure.DatabaseError.NotFound).bind()
    }
}

private val GrantReviewerRoleStep = DatabaseSteps.update<Pair<Int, Int>>(
    SafeSQL.insert(
        """
        INSERT INTO global_user_roles (user_id, role, granted_by)
        VALUES (?, ?, ?)
        ON CONFLICT (user_id, role) WHERE is_active DO NOTHING
        """.trimIndent()
    ),
    parameterSetter = { st, (userId, grantedBy) ->
        st.setInt(1, userId)
        st.setString(2, IDEA_REVIEWER_ROLE)
        st.setInt(3, grantedBy)
    },
)

private val RevokeReviewerRoleStep = DatabaseSteps.update<Int>(
    SafeSQL.update(
        """
        UPDATE global_user_roles SET is_active = FALSE, updated_at = CURRENT_TIMESTAMP
        WHERE user_id = ? AND role = ? AND is_active
        """.trimIndent()
    ),
    parameterSetter = { st, userId ->
        st.setInt(1, userId)
        st.setString(2, IDEA_REVIEWER_ROLE)
    },
)
