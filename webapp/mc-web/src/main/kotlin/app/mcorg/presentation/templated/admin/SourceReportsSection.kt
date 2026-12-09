package app.mcorg.presentation.templated.admin

import app.mcorg.pipeline.resources.SourceChosenBy
import app.mcorg.pipeline.resources.SourceReportGroup
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.emptyNote
import app.mcorg.presentation.templated.dsl.itemKind
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.section
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.utils.formatAsDate
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.pre
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.summary
import kotlinx.html.ul

const val SOURCE_REPORTS_ID = "admin-source-reports"
const val SOURCE_REPORTS_RESOLVE_PATH = "/admin/source-reports/resolve"

/**
 * Reports that the planner chose a wrong source (MCO-249). One line per (version, item, chosen
 * source), however many players and builds reported it, with the latest snapshot to reproduce it
 * from: the alternatives with their prices, the project's choices and the `cost-diagnostics why`
 * breakdown. Resolve closes the whole line once it is fixed, or judged right.
 */
fun FlowContent.sourceReportsSection(groups: List<SourceReportGroup>) {
    section(title = "Reported sources", tight = true) {
        div {
            id = SOURCE_REPORTS_ID
            sourceReportsBody(groups)
        }
    }
}

/** What Resolve answers with: the queue re-drawn from what is still open. */
fun sourceReportsFragment(groups: List<SourceReportGroup>): String = createHTML().div {
    id = SOURCE_REPORTS_ID
    sourceReportsBody(groups)
}

private fun FlowContent.sourceReportsBody(groups: List<SourceReportGroup>) {
    if (groups.isEmpty()) {
        emptyNote("No open reports.")
        return
    }
    ul("source-report-queue") {
        groups.forEach { group ->
            li("source-report-queue__group") {
                details {
                    summary("source-report-queue__summary") {
                        span("source-report-queue__item") { +itemKind(group.itemName).first }
                        span("source-report-queue__meta") {
                            val count = group.reports.size
                            val what = group.chosenSource ?: group.nodeStatus.lowercase()
                            val reports = "$count report${if (count == 1) "" else "s"}"
                            +"${group.minecraftVersion} · $what · $reports since ${group.firstReportedAt.formatAsDate()}"
                        }
                    }
                    div("source-report-queue__body") {
                        p("subtle") { +"${group.itemId}, ${group.nodeStatus.lowercase().replace('_', ' ')}" }
                        ul("source-report-queue__reports") {
                            group.reports.forEach { report ->
                                li {
                                    // Three values at most: whose pin it was rides on the kind.
                                    val pin = if (report.chosenBy == SourceChosenBy.PLAYER) " (their own pin)" else ""
                                    +"${report.kind.label}$pin · ${report.reporterUsername ?: "a player with no profile"} · "
                                    val projectId = report.projectId
                                    if (projectId != null) {
                                        a(href = Link.Worlds.world(report.worldId).project(projectId).to) { +(report.projectName ?: "project $projectId") }
                                    } else {
                                        +"deleted project"
                                    }
                                    report.note?.let { p("source-report-queue__note") { +it } }
                                }
                            }
                        }
                        snapshotBlock("Alternatives, cheapest first", group.alternatives)
                        snapshotBlock("The project's choices", group.overrides)
                        group.costBreakdown?.let { snapshotBlock("cost-diagnostics why", it) }
                        secondaryButton(small = true) {
                            type = ButtonType.button
                            hxPost(SOURCE_REPORTS_RESOLVE_PATH)
                            attributes["hx-vals"] = resolveVals(group)
                            hxTarget("#$SOURCE_REPORTS_ID")
                            hxSwap("outerHTML")
                            +"Resolve"
                        }
                    }
                }
            }
        }
    }
}

private fun FlowContent.snapshotBlock(label: String, text: String) {
    sectionHeading(label, level = 3)
    pre("source-report-queue__pre") { +text }
}

/** The group's key as `hx-vals` JSON. Every value is escaped: item ids and filenames are data. */
private fun resolveVals(group: SourceReportGroup): String {
    fun json(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    val parts = buildList {
        add("\"version\":${json(group.minecraftVersion)}")
        add("\"item\":${json(group.itemId)}")
        group.chosenSource?.let { add("\"source\":${json(it)}") }
    }
    return parts.joinToString(",", "{", "}")
}
