package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Production
import app.mcorg.domain.isDemoUserInProduction
import app.mcorg.domain.model.user.Role
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.auth.commonsteps.ConvertTokenStep
import app.mcorg.pipeline.auth.commonsteps.IsUserBannedStep
import app.mcorg.pipeline.auth.commonsteps.GetTokenStep
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.handler.UNEXPECTED_ERROR_TITLE
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.unexpectedErrorMessage
import app.mcorg.presentation.handler.respondRefusal
import app.mcorg.presentation.templated.error.BANNED_MESSAGE
import app.mcorg.presentation.templated.error.BANNED_TITLE
import app.mcorg.presentation.templated.error.bannedPage
import app.mcorg.presentation.utils.currentUserOrNull
import app.mcorg.presentation.utils.getIdeaCommentId
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.callid.callId
import io.ktor.server.request.*
import io.ktor.server.response.*
import org.slf4j.LoggerFactory

/** A 403 the person can see: the alert under HTMX, the forbidden page on a page load. */
internal suspend fun ApplicationCall.forbid(reason: String) =
    respondRefusal(HttpStatusCode.Forbidden, "Not authorized", reason, alertId = "not-authorized-error")

/**
 * The world role plugins' answer to [ValidateWorldMemberRole]. Fails closed on **any** failure,
 * not only on `NotAuthorized`: a lookup that cannot answer refuses the request too, with the error
 * page (500) rather than the 403, because the failure is ours and not the user's (MCO-781).
 */
private suspend fun ApplicationCall.refuseUnlessPermitted(result: Result<AppFailure, Unit>, reason: String) {
    if (result !is Result.Failure) return
    when (result.error) {
        is AppFailure.AuthError.NotAuthorized -> forbid(reason)
        else -> defaultHandleError(result.error)
    }
}

val AdminPlugin = createRouteScopedPlugin("AdminPlugin") {
    onUnansweredCall {
        if (!it.getUser().isSuperAdmin) {
            it.respond(HttpStatusCode.NotFound)
        }
    }
}

val WorldAdminPlugin = createRouteScopedPlugin("WorldAdminPlugin") {
    onUnansweredCall {
        val user = it.getUser()
        val worldId = it.getWorldId()

        val result = ValidateWorldMemberRole<Unit>(user, Role.ADMIN, worldId).process(Unit)
        it.refuseUnlessPermitted(result, "You don't have permission to access this world.")
    }
}

/**
 * Verifies the authenticated user is a member of the path world — ANY role (owner, admin,
 * or plain member), just not banned from it. `Role.MEMBER` is the lowest non-banned role
 * level, so `world_role <= MEMBER.level` in [ValidateWorldMemberRole] admits every
 * membership row and rejects both non-members and banned members. Use this to close IDOR
 * gaps on routes that only need "is a participant in this world", not a specific privilege
 * tier (compare [WorldAdminPlugin] / [WorldOwnerPlugin] for elevated-role gates).
 */
val WorldParticipantPlugin = createRouteScopedPlugin("WorldParticipantPlugin") {
    onUnansweredCall {
        val user = it.getUser()
        val worldId = it.getWorldId()

        val result = ValidateWorldMemberRole<Unit>(user, Role.MEMBER, worldId).process(Unit)
        it.refuseUnlessPermitted(result, "You don't have permission to access this world.")
    }
}

val WorldOwnerPlugin = createRouteScopedPlugin("WorldOwnerPlugin") {
    onUnansweredCall {
        val user = it.getUser()
        val worldId = it.getWorldId()

        val result = ValidateWorldMemberRole<Unit>(user, Role.OWNER, worldId).process(Unit)
        it.refuseUnlessPermitted(result, "Only the world owner can perform this action.")
    }
}

/**
 * Refuses a globally banned user every route under it.
 *
 * Fails closed (MCO-275): when [IsUserBannedStep] cannot answer, the request is refused with a
 * 503 and the generic error (with the call id), not let through and not shown the suspension
 * page: the failure is ours, not a ban. The `/api/v1` gates answer the same failure with the same
 * status. No log line here, because `DatabaseSteps` has already logged the failure at ERROR.
 */
val BannedPlugin = createRouteScopedPlugin("BannedPlugin") {
    onUnansweredCall {
        val userId = runCatching { it.getUser().id }.getOrNull() ?: return@onUnansweredCall

        when (val banned = IsUserBannedStep.process(userId)) {
            is Result.Success -> if (banned.value) it.respondBanned()
            is Result.Failure -> it.respondRefusal(
                HttpStatusCode.ServiceUnavailable,
                UNEXPECTED_ERROR_TITLE,
                unexpectedErrorMessage(it.callId),
                alertId = "generic-error",
            )
        }
    }
}

/**
 * The suspended page on a page load, and the same words as an alert under HTMX: htmx swaps no
 * error response into its target (`noSwap`, `Layout.kt`), so a whole page there shows nothing.
 */
private suspend fun ApplicationCall.respondBanned() {
    if (request.headers["HX-Request"] == "true") {
        respondRefusal(HttpStatusCode.Forbidden, BANNED_TITLE, BANNED_MESSAGE, alertId = "banned-error")
    } else {
        respondHtml(bannedPage(currentUserOrNull()), HttpStatusCode.Forbidden)
    }
}

/**
 * Gates mutation of an idea comment to the people entitled to it: its author, the owner of the
 * idea it sits under, or a superadmin.
 *
 * Before MCO-351 there was no check at all — `DELETE FROM idea_comments WHERE id = ?` was the
 * entire authorization story, and the Delete button being hidden unless `commenterId == userId`
 * was the only thing standing between the hub and a loop that wiped its whole comment and rating
 * history.
 *
 * Deliberately a plugin rather than a step inside the pipeline: mc-web's rule is that
 * authorization is visible from the route tree. Install it after [IdeaCommentParamPlugin], which
 * establishes that the comment is reachable under this idea in the first place.
 *
 * That ordering does *not* by itself mean this body can assume the param plugin succeeded: a
 * plugin's `onCall` runs even after an earlier one has refused. When the param plugin 404'd a
 * mismatched comment id, `getIdeaCommentId()` here threw `No instance for key` on every such
 * request. [onUnansweredCall] is what makes the assumption hold.
 */
val IdeaCommentAuthorPlugin = createRouteScopedPlugin("IdeaCommentAuthorPlugin") {
    onUnansweredCall { call ->
        val user = call.getUser()
        if (user.isSuperAdmin) return@onUnansweredCall

        val commentId = call.getIdeaCommentId()
        val ideaId = call.getIdeaId()

        val permitted = DatabaseSteps.query<Unit, Boolean>(
            sql = SafeSQL.select(
                """
                SELECT EXISTS(
                    SELECT 1 FROM idea_comments c
                    JOIN ideas i ON i.id = c.idea_id
                    WHERE c.id = ? AND c.idea_id = ? AND (c.commenter_id = ? OR i.created_by = ?)
                )
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setInt(1, commentId)
                statement.setInt(2, ideaId)
                statement.setInt(3, user.id)
                statement.setInt(4, user.id)
            },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) },
        ).process(Unit)

        // Fails closed: a database error denies rather than admits.
        if (permitted !is Result.Success || !permitted.value) {
            call.forbid("You can only delete your own comments.")
        }
    }
}

/**
 * Only the design's creator passes — superadmins included, who may edit a design (see
 * [IdeaEditorPlugin]) but not delete it (MCO-624). Must come after [IdeaParamPlugin], whose id it reads.
 *
 * This check used to live in the delete pipeline as `.map { if (owner) success else failure }`,
 * which wraps the failure in a success: every signed-in user could delete every design they
 * could see.
 */
val IdeaOwnerPlugin = createRouteScopedPlugin("IdeaOwnerPlugin") {
    onUnansweredCall { call ->
        val user = call.getUser()
        val ideaId = call.getIdeaId()

        val permitted = DatabaseSteps.query<Unit, Boolean>(
            sql = SafeSQL.select("SELECT EXISTS(SELECT 1 FROM ideas WHERE id = ? AND created_by = ?)"),
            parameterSetter = { statement, _ ->
                statement.setInt(1, ideaId)
                statement.setInt(2, user.id)
            },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) },
        ).process(Unit)

        // Fails closed: a database error denies rather than admits.
        if (permitted !is Result.Success || !permitted.value) {
            call.forbid("You can only change your own designs.")
        }
    }
}

/**
 * Editing a design, and changing whether it is shared: its creator, or a superadmin (MCO-640).
 * Must come after [IdeaParamPlugin], whose id it reads.
 *
 * Both used to be checked inside their handlers (the revert to a draft, and the publish), against
 * the rule that authorization lives in route plugins.
 */
val IdeaEditorPlugin = createRouteScopedPlugin("IdeaEditorPlugin") {
    onUnansweredCall { call ->
        val user = call.getUser()
        if (user.isSuperAdmin) return@onUnansweredCall
        val ideaId = call.getIdeaId()

        val permitted = DatabaseSteps.query<Unit, Boolean>(
            sql = SafeSQL.select("SELECT EXISTS(SELECT 1 FROM ideas WHERE id = ? AND created_by = ?)"),
            parameterSetter = { statement, _ ->
                statement.setInt(1, ideaId)
                statement.setInt(2, user.id)
            },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) },
        ).process(Unit)

        // Fails closed: a database error denies rather than admits.
        if (permitted !is Result.Success || !permitted.value) {
            call.forbid("Only the person who created this design can change it.")
        }
    }
}

/**
 * What a demo user may still reach in Production: only the way out. Sign-out clears the cookie, so
 * a demo session that got there anyway can end itself instead of meeting a 403 on every page.
 * Exact method and path, so nothing under or beside it is admitted.
 */
private val DEMO_USER_ALLOWLIST = setOf(HttpMethod.Get to "/auth/sign-out")

/**
 * Refuses every request from a demo user in Production except [DEMO_USER_ALLOWLIST]:
 * deny-by-default (MCO-406).
 *
 * Not a method check: a state-changing GET would pass one, and so would every route added later
 * without anyone deciding it should. A demo user should not exist in Production at all, since demo sign-in
 * answers 404 there (MCO-352). So this is a backstop for that 404 regressing, and the right
 * backstop for "this identity should not be here" refuses everything but sign-out, reads included.
 * A new route needs no entry here to be covered.
 *
 * Off in TEST and Local, deliberately. On a PR preview (TEST) demo sign-in is the only way in
 * (`SKIP_MICROSOFT_SIGN_IN=true`), so a read-only demo user would make every preview look-only;
 * the preview's control is `PREVIEW_PASSWORD` (see [configurePreviewGate]). In Local every
 * worktree session signs in as the demo user to drive writes.
 */
val DemoUserPlugin = createRouteScopedPlugin("DemoUserPlugin") {
    onUnansweredCall {
        if (AppConfig.env == Production) {
            val user = GetTokenStep(AUTH_COOKIE)
                .process(it.request.cookies)
                .getOrNull()
                ?.let { token ->
                    ConvertTokenStep(ISSUER)
                        .process(token)
                        .getOrNull()
                }
            val allowed = (it.request.httpMethod to it.request.path()) in DEMO_USER_ALLOWLIST
            if (user !== null && user.isDemoUserInProduction() && !allowed) {
                val logger = LoggerFactory.getLogger("DemoUserPlugin")
                // path(), not uri() (MCO-339): uri includes the query string, path does not.
                logger.warn("Refused ${it.request.httpMethod} request from demo user '${user.minecraftUsername}' to ${it.request.path()}")
                it.forbid("The demo account is not available here.")
            }
        }
    }
}
