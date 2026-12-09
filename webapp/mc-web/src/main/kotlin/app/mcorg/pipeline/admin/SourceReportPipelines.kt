package app.mcorg.pipeline.admin

import app.mcorg.pipeline.resources.GetOpenSourceReportGroupsStep
import app.mcorg.pipeline.resources.ResolveSourceReportGroupStep
import app.mcorg.pipeline.resources.SourceReportGroupKey
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.handler.respondBadRequest
import app.mcorg.presentation.templated.admin.sourceReportsFragment
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/**
 * POST /admin/source-reports/resolve (MCO-249), under `AdminPlugin`: closes every open report about
 * one source for one item in one version, and answers with the queue re-drawn.
 *
 * Form params `version`, `item`, and `source` (absent for a node that had none: supplied, blocked,
 * an open tag). A group already closed elsewhere answers not found.
 */
suspend fun ApplicationCall.handleResolveSourceReports() {
    val params = receiveParameters()
    val version = params["version"]?.takeIf { it.isNotBlank() }
    val item = params["item"]?.takeIf { it.isNotBlank() }
    if (version == null || item == null) {
        respondBadRequest()
        return
    }
    val key = SourceReportGroupKey(version, item, params["source"]?.takeIf { it.isNotBlank() })
    handlePipeline(onSuccess = { groups -> respondHtml(sourceReportsFragment(groups)) }) {
        ResolveSourceReportGroupStep.run(key)
        GetOpenSourceReportGroupsStep.run(Unit)
    }
}
