package app.mcorg.presentation.templated.admin

import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.emptyNote
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.section
import app.mcorg.presentation.templated.utils.formatAsDate
import app.mcorg.storage.FileKind
import app.mcorg.storage.FileStorage
import app.mcorg.storage.OpenFileReport
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.stream.createHTML
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr

const val FILE_REPORTS_ID = "admin-file-reports"

/**
 * The queue of reported files (MCO-780), first on the admin page because it is the one part that
 * waits on the operator. Each reported file is hidden everywhere else; this is the only place that
 * still shows it ([FileStorage.signedUrlForReview]), so the operator can judge it.
 *
 * The queue knows the file, not what links to it: `stored_file` is pointed at by each feature's own
 * table, so naming the design is a join that feature adds.
 */
fun FlowContent.fileReportsSection(reports: List<OpenFileReport>) {
    section(title = "Reported files", tight = true) {
        fileReports(reports)
    }
}

private fun FlowContent.fileReports(reports: List<OpenFileReport>) {
    div {
        id = FILE_REPORTS_ID
        fileReportsBody(reports)
    }
}

/** What an action answers with: the queue re-drawn from what is still open. */
fun fileReportsFragment(reports: List<OpenFileReport>): String = createHTML().div {
    id = FILE_REPORTS_ID
    fileReportsBody(reports)
}

private fun FlowContent.fileReportsBody(reports: List<OpenFileReport>) {
    if (reports.isEmpty()) {
        emptyNote("No open reports.")
        return
    }
    table(classes = "data-table") {
        thead {
            tr {
                th { +"File" }
                th { +"Reason" }
                th { +"Contact" }
                th { +"Reported" }
                th { +"Actions" }
            }
        }
        tbody {
            reports.forEach { report ->
                tr {
                    id = "file-report-${report.id}"
                    td {
                        attributes["data-label"] = "File"
                        val url = FileStorage.signedUrlForReview(report.file)
                        val name = when (report.file.kind) {
                            FileKind.IMAGE -> "Image"
                            FileKind.LITEMATIC -> "Schematic"
                        }
                        if (url != null) {
                            a(href = url, target = "_blank") {
                                attributes["rel"] = "noopener noreferrer"
                                +name
                            }
                        } else {
                            +name
                        }
                    }
                    td {
                        attributes["data-label"] = "Reason"
                        +report.reason.label
                    }
                    td {
                        attributes["data-label"] = "Contact"
                        +(report.contact ?: "none given")
                        report.reporterUsername?.let { +" (signed in as $it)" }
                    }
                    td {
                        attributes["data-label"] = "Reported"
                        +report.createdAt.formatAsDate()
                    }
                    td {
                        attributes["data-label"] = "Actions"
                        div("data-table__actions") {
                            fileReportActions(report)
                        }
                    }
                }
            }
        }
    }
}

private fun FlowContent.fileReportActions(report: OpenFileReport) {
    val url = Link.AdminDashboard.file(report.file.id)
    ghostButton(small = true) {
        type = ButtonType.button
        hxPost("$url/restore")
        hxTarget("#$FILE_REPORTS_ID")
        hxSwap("outerHTML")
        +"Restore"
    }
    dangerButton(small = true) {
        type = ButtonType.button
        hxDeleteWithConfirm(
            url = url,
            title = "Remove file",
            confirmLabel = "Remove file",
            description = "The file is deleted for good. The design it belongs to stays listed, with its credit and source.",
        )
        hxTarget("#$FILE_REPORTS_ID")
        hxSwap("outerHTML")
        +"Remove"
    }
}
