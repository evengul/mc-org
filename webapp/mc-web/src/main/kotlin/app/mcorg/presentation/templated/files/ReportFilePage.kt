package app.mcorg.presentation.templated.files

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.section
import app.mcorg.storage.FILE_REPORT_CONTACT_MAX
import app.mcorg.storage.FileReportReason
import app.mcorg.storage.StoredFile
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import java.util.UUID

const val REPORT_FILE_PATH = "/files/report"

/**
 * The link every offered file sits beside (MCO-780): a design's images, a design's `.litematic`
 * downloads. One component, so each place that offers a file only has to call it.
 */
fun FlowContent.reportFileLink(file: StoredFile) {
    a(href = "$REPORT_FILE_PATH?file=${file.id}", classes = "report-file-link") {
        attributes["rel"] = "nofollow"
        +"Report this file"
    }
}

/** What the page says after a POST. */
sealed interface ReportFileOutcome {
    /** The form, with a message when the last attempt was refused. */
    data class Form(val error: String? = null, val reason: FileReportReason? = null, val contact: String = "") : ReportFileOutcome
    data object Reported : ReportFileOutcome
    data object NoLongerOffered : ReportFileOutcome
}

/**
 * The report form, readable and submittable signed out (a shared design is). A plain form rather
 * than htmx: it is a page of its own, reached from a link, and must work for anyone.
 */
fun reportFilePage(user: TokenProfile?, fileId: UUID, outcome: ReportFileOutcome, signInHref: String): String = pageShell(
    pageTitle = "Report a file",
    user = user,
) {
    appHeader(user = user, signInHref = signInHref, breadcrumbBlock = { current("Report a file") })
    main {
        container {
            pageHeading(
                title = "Report a file",
                meta = "Seam stops showing a file as soon as it is reported. Its operator then looks at the report and restores the file or removes it.",
            )
            section(card = true) {
                when (outcome) {
                    is ReportFileOutcome.Form -> reportForm(fileId, outcome)
                    ReportFileOutcome.Reported -> div("callout callout--success") {
                        id = "report-file-done"
                        attributes["role"] = "note"
                        div("callout__body") {
                            span("callout__lead") { +"The file is hidden." }
                            +" It stays hidden until the report has been looked at. Thank you."
                        }
                    }
                    ReportFileOutcome.NoLongerOffered -> p("section__subtitle") {
                        id = "report-file-gone"
                        +"That file is no longer offered on Seam."
                    }
                }
            }
        }
    }
}

private fun FlowContent.reportForm(fileId: UUID, outcome: ReportFileOutcome.Form) {
    if (outcome.error != null) {
        p("form-error") { id = "report-file-error"; +outcome.error }
    }
    form(classes = "stack") {
        method = FormMethod.post
        action = REPORT_FILE_PATH
        input(type = InputType.hidden, name = "file") { value = fileId.toString() }
        fieldSet("stack report-file__reasons") {
            legend("form-label") { +"Why are you reporting it?" }
            FileReportReason.entries.forEach { reason ->
                label("filter-radio-label") {
                    input(type = InputType.radio, name = "reason", classes = "category-radio") {
                        value = reason.name
                        required = true
                        checked = reason == outcome.reason
                    }
                    +reason.label
                }
            }
        }
        div {
            label(classes = "form-label") {
                htmlFor = "report-contact"
                +"How can Seam reach you? (optional)"
            }
            input(type = InputType.text, name = "contact", classes = "form-control") {
                id = "report-contact"
                maxLength = FILE_REPORT_CONTACT_MAX.toString()
                autoComplete = "off"
                placeholder = "An email address or a Discord name"
                value = outcome.contact
            }
            p("form-help-text") {
                +"Only Seam's operator sees it, and it is deleted once the report is dealt with. See "
                a(href = "/privacy#uploads") { +"Privacy" }
                +"."
            }
        }
        div {
            primaryButton {
                type = ButtonType.submit
                +"Report and hide the file"
            }
        }
    }
}
