package app.mcorg.pipeline.admin

import app.mcorg.pipeline.admin.commonsteps.CountManagedWorldsStep
import app.mcorg.pipeline.admin.commonsteps.GetManagedWorldsInput
import app.mcorg.pipeline.admin.commonsteps.GetManagedWorldsStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxPartial
import app.mcorg.presentation.templated.admin.AdminTable
import app.mcorg.presentation.templated.admin.paginationInfoBody
import app.mcorg.presentation.templated.admin.worldRows
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*
import kotlinx.html.TBODY
import kotlinx.html.stream.createHTML
import kotlinx.html.visit

suspend fun ApplicationCall.handleSearchManagedWorlds() {
    val input = GetManagedWorldsInput(
        query = this.request.queryParameters["query"] ?: "",
        page = this.request.queryParameters["page"]?.toIntOrNull() ?: 1,
        pageSize = this.request.queryParameters["pageSize"]?.toIntOrNull() ?: 10
    )

    handlePipeline(
        onSuccess = { (worlds, count) ->
            respondHtml(
                createHTML().hxPartial(target = "#admin-world-rows", swap = "outerHTML") {
                    TBODY(emptyMap(), consumer).visit { worldRows(worlds) }
                } + createHTML().hxPartial(target = "#pagination-info-worlds") {
                    paginationInfoBody(count, input.page, AdminTable.WORLDS)
                }
            )
        }
    ) {
        val (worlds, count) = parallel(
            { GetManagedWorldsStep.run(input) },
            { CountManagedWorldsStep.run(input.query) },
        )
        worlds to count
    }
}
