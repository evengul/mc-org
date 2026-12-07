package app.mcorg.pipeline.admin

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.admin.fileReportsFragment
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.storage.GetOpenFileReportsStep
import app.mcorg.storage.RemoveReportedFileStep
import app.mcorg.storage.RestoreReportedFileStep
import io.ktor.server.application.ApplicationCall
import java.util.UUID

/**
 * The operator's two answers to a reported file (MCO-780), under `AdminPlugin`. Each answers with
 * the queue re-drawn, so the file's rows leave it.
 */
suspend fun ApplicationCall.handleRestoreReportedFile() {
    val fileId = fileIdParameter()
    handlePipeline(onSuccess = { reports -> respondHtml(fileReportsFragment(reports)) }) {
        RestoreReportedFileStep.run(fileId ?: Result.failure(AppFailure.DatabaseError.NotFound).bind())
        GetOpenFileReportsStep.run(Unit)
    }
}

/** Deletes the bytes for good; the row stays, REMOVED, so the design keeps its credit and source. */
suspend fun ApplicationCall.handleRemoveReportedFile() {
    val fileId = fileIdParameter()
    handlePipeline(onSuccess = { reports -> respondHtml(fileReportsFragment(reports)) }) {
        RemoveReportedFileStep().run(fileId ?: Result.failure(AppFailure.DatabaseError.NotFound).bind())
        GetOpenFileReportsStep.run(Unit)
    }
}

private fun ApplicationCall.fileIdParameter(): UUID? =
    parameters["fileId"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
