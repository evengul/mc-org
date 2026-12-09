package app.mcorg.pipeline.idea

import app.mcorg.pipeline.idea.review.CountReviewQueueStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.ideasPage
import app.mcorg.presentation.utils.currentUserOrNull
import app.mcorg.presentation.utils.pageUri
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.presentation.utils.signInRedirectUrl
import io.ktor.server.application.*

/**
 * `GET /designs`. The search form targets this same address and swaps the results out of the
 * page it gets back (`hx-select`), so every request, a search, a reload or a history restore,
 * gets the whole page.
 *
 * Read signed out too (MCO-691): with no player the library is what is shared, and nothing else.
 */
suspend fun ApplicationCall.handleGetIdeas() {
    val user = currentUserOrNull()
    val filters = DesignFilters.parse(request.queryParameters)

    handlePipeline(
        onSuccess = { (library, waiting) ->
            val view = DesignLibrary.view(library, filters, viewerId = user?.id)
            respondHtml(ideasPage(user = user, view = view, filters = filters, signInHref = signInRedirectUrl(pageUri()), waitingForReview = waiting))
        }
    ) {
        val library = GetDesignSummariesStep.run(DesignLibraryInput(viewerId = user?.id, unknownAuthorOnly = filters.unknownAuthorOnly, sourceMissingOnly = filters.sourceMissingOnly))
        // Only a reviewer is told what waits (MCO-311, RV1): one count, no query for anyone else.
        val waiting = if (user != null && user.isIdeaReviewer) CountReviewQueueStep.run(user.id) else 0
        library to waiting
    }
}
