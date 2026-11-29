package app.mcorg.pipeline.idea.createfragments

import app.mcorg.pipeline.ValidationSteps
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.createwizard.addedTeamMemberFragment
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

/** A team far larger than any real one; past it the form is being driven by something else. */
private const val MAX_TEAM_MEMBER_INDEX = 49

/**
 * One blank team-member row at `index`, swapped onto the end of the list, plus the "+ Add Team
 * Member" button out of band, now asking for `index + 1`.
 */
suspend fun ApplicationCall.handleGetTeamMemberField() {
    val parameters = request.queryParameters

    handlePipeline(
        onSuccess = { index -> respondHtml(addedTeamMemberFragment(index)) }
    ) {
        val index = ValidationSteps.requiredInt("index") { AppFailure.ValidationError(listOf(it)) }.run(parameters)
        ValidationSteps.validateRange("index", min = 0, max = MAX_TEAM_MEMBER_INDEX) {
            AppFailure.ValidationError(listOf(it))
        }.run(index)
    }
}
