package app.mcorg.presentation.plugins

import app.mcorg.domain.idea.ideaVisibilityOf
import app.mcorg.domain.idea.isVisibleTo
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.templated.error.designNotFoundPage
import app.mcorg.presentation.utils.currentUserOrNull
import app.mcorg.presentation.utils.getUserOrNull
import app.mcorg.presentation.utils.isHtmxRequest
import app.mcorg.presentation.utils.pageUri
import app.mcorg.presentation.utils.signInRedirectUrl
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin

/**
 * A private idea is visible only to its creator (MCO-291).
 *
 * Installed on the whole `/designs/{ideaId}` subtree rather than just the detail page: importing,
 * favouriting and commenting would each otherwise be a way to reach someone else's private design.
 *
 * Responds 404 rather than 403 — telling a stranger "this exists but is not yours" leaks the
 * existence of every private design.
 *
 * Must be installed *after* IdeaParamPlugin, which is what puts the id on the call.
 */
val IdeaVisibilityPlugin = createRouteScopedPlugin("IdeaVisibilityPlugin") {
    onUnansweredCall { call ->
        val ideaId = call.getIdeaId()
        // Null on a page read signed out (MCO-691), which isVisibleTo reads as "shared only".
        val user = call.getUserOrNull()

        val result = DatabaseSteps.query<Int, Pair<String, Int>>(
            sql = SafeSQL.select("SELECT visibility, created_by FROM ideas WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setInt(1, id) },
            resultMapper = { rs ->
                rs.next()
                rs.getString("visibility") to rs.getInt("created_by")
            }
        ).process(ideaId)

        when (result) {
            is Result.Failure -> call.defaultHandleError(result.error)
            is Result.Success -> {
                val (visibility, createdBy) = result.value
                if (!ideaVisibilityOf(visibility).isVisibleTo(user, createdBy)) {
                    call.respondDesignNotFound()
                }
            }
        }
    }
}

/**
 * The 404 for a design that is not there for this reader: missing, deleted or not shared, in the
 * same words for each (MCO-743 S4). Under htmx it is the usual alert, since a fragment request has
 * no page to replace.
 */
suspend fun ApplicationCall.respondDesignNotFound() {
    if (isHtmxRequest()) {
        defaultHandleError(AppFailure.DatabaseError.NotFound)
    } else {
        respondNotFoundPage(designNotFoundPage(currentUserOrNull(), signInRedirectUrl(pageUri())))
    }
}
