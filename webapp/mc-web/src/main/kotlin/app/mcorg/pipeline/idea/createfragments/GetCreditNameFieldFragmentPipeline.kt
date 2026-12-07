package app.mcorg.pipeline.idea.createfragments

import app.mcorg.presentation.templated.idea.createwizard.addedCreditNameFragment
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

/**
 * One more blank name, appended by "+ Add another name" (MCO-453): under "I did" with `?for=self`,
 * under "Someone else" otherwise.
 */
suspend fun ApplicationCall.handleGetCreditNameField() {
    respondHtml(addedCreditNameFragment(withSelf = request.queryParameters["for"] == "self"))
}
