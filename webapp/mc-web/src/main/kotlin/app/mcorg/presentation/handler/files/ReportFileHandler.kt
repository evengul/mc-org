package app.mcorg.presentation.handler.files

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.plugins.rateLimited
import app.mcorg.presentation.security.isCrossOriginPost
import app.mcorg.presentation.templated.files.REPORT_FILE_PATH
import app.mcorg.presentation.templated.files.ReportFileOutcome
import app.mcorg.presentation.templated.files.reportFilePage
import app.mcorg.presentation.utils.currentUserOrNull
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.presentation.utils.signInRedirectUrl
import app.mcorg.storage.FILE_REPORT_CONTACT_MAX
import app.mcorg.storage.FileReportReason
import app.mcorg.storage.ReportFileInput
import app.mcorg.storage.ReportFileStep
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import java.util.UUID

/**
 * `/files/report` (MCO-780): anyone, signed in or not, reports a stored file, and the report hides
 * it at once. AuthPlugin exempts this exact path, so the player is read here with
 * `currentUserOrNull()` and recorded when there is one.
 *
 * The form is a constant and reads nothing, so only the POST is limited: it is the write.
 */
fun Route.reportFileRoutes() {
    route(REPORT_FILE_PATH) {
        get {
            call.handleGetReportFile()
        }
        rateLimited(SeamRateLimit.FILE_REPORT_BURST) {
            rateLimited(SeamRateLimit.FILE_REPORT_SUSTAINED) {
                post {
                    call.handleReportFile()
                }
            }
        }
    }
}

/** A visitor who signs in from this page comes back to the same form. */
private fun signInBack(fileId: UUID): String = signInRedirectUrl("$REPORT_FILE_PATH?file=$fileId")

private fun String?.toFileId(): UUID? = this?.let { runCatching { UUID.fromString(it) }.getOrNull() }

suspend fun ApplicationCall.handleGetReportFile() {
    val user = currentUserOrNull()
    val fileId = request.queryParameters["file"].toFileId()
    if (fileId == null) {
        // Not a file id at all: StatusPages answers a 404 with the not-found page.
        respond(HttpStatusCode.NotFound)
        return
    }
    respondHtml(reportFilePage(user, fileId, ReportFileOutcome.Form(), signInBack(fileId)))
}

suspend fun ApplicationCall.handleReportFile() {
    val user = currentUserOrNull()
    val params = receiveParameters()
    val fileId = params["file"].toFileId()
    if (fileId == null) {
        // Not a file id at all: StatusPages answers a 404 with the not-found page.
        respond(HttpStatusCode.NotFound)
        return
    }
    val reason = params["reason"]?.let { name -> FileReportReason.entries.firstOrNull { it.name == name } }
    val contact = params["contact"]?.trim().orEmpty()

    fun refuse(message: String, status: HttpStatusCode) = reportFilePage(
        user, fileId, ReportFileOutcome.Form(error = message, reason = reason, contact = contact), signInBack(fileId),
    ) to status

    val refusal = when {
        isCrossOriginPost() ->
            refuse("This report could not be verified. Open the report page from Seam and try again.", HttpStatusCode.Forbidden)
        reason == null -> refuse("Choose why you are reporting the file.", HttpStatusCode.BadRequest)
        contact.length > FILE_REPORT_CONTACT_MAX ->
            refuse("Keep the contact under $FILE_REPORT_CONTACT_MAX characters.", HttpStatusCode.BadRequest)
        else -> null
    }
    if (refusal != null) {
        respondHtml(refusal.first, refusal.second)
        return
    }

    val input = ReportFileInput(
        fileId = fileId,
        reason = reason!!,
        contact = contact.ifEmpty { null },
        reporterUserId = user?.id,
    )
    when (val result = ReportFileStep.process(input)) {
        is Result.Success -> respondHtml(reportFilePage(user, fileId, ReportFileOutcome.Reported, signInBack(fileId)))
        is Result.Failure -> when (result.error) {
            // Gone rather than NotFound: StatusPages replaces every 404 body with its own page, and
            // this one should say the file is no longer offered.
            AppFailure.DatabaseError.NotFound ->
                respondHtml(reportFilePage(user, fileId, ReportFileOutcome.NoLongerOffered, signInBack(fileId)), HttpStatusCode.Gone)
            else -> {
                val (page, status) = refuse("Something went wrong saving the report. Please try again.", HttpStatusCode.InternalServerError)
                respondHtml(page, status)
            }
        }
    }
}
