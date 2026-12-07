package app.mcorg.pipeline.idea

import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.ideasPage
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*

/**
 * `GET /designs`. The search form targets this same address and swaps the results out of the
 * page it gets back (`hx-select`), so every request, a search, a reload or a history restore,
 * gets the whole page.
 */
suspend fun ApplicationCall.handleGetIdeas() {
    val user = this.getUser()
    val filters = DesignFilters.parse(request.queryParameters)

    handlePipeline(
        onSuccess = { library ->
            val view = DesignLibrary.view(library, filters, viewerId = user.id)
            respondHtml(ideasPage(user = user, view = view, filters = filters))
        }
    ) {
        GetDesignSummariesStep.run(DesignLibraryInput(viewerId = user.id, unknownAuthorOnly = filters.unknownAuthorOnly))
    }
}
