package app.mcorg.pipeline.admin

import app.mcorg.pipeline.admin.commonsteps.CountManagedUsersStep
import app.mcorg.pipeline.admin.commonsteps.GetManagedUsersInput
import app.mcorg.pipeline.admin.commonsteps.GetManagedUsersStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxPartial
import app.mcorg.presentation.templated.admin.AdminTable
import app.mcorg.presentation.templated.admin.paginationInfoBody
import app.mcorg.presentation.templated.admin.userRows
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*
import kotlinx.html.TBODY
import kotlinx.html.stream.createHTML
import kotlinx.html.visit

suspend fun ApplicationCall.handleSearchManagedUsers() {
    val query = this.request.queryParameters["query"] ?: ""
    val page = this.request.queryParameters["page"]?.toIntOrNull() ?: 1
    val pageSize = this.request.queryParameters["pageSize"]?.toIntOrNull() ?: 10

    handlePipeline(
        onSuccess = { (users, count) ->
            respondHtml(
                createHTML().hxPartial(target = "#admin-user-rows", swap = "outerHTML") {
                    TBODY(emptyMap(), consumer).visit { userRows(users) }
                } + createHTML().hxPartial(target = "#pagination-info-users") {
                    paginationInfoBody(count, page, AdminTable.USERS)
                }
            )
        }
    ) {
        val (users, count) = parallel(
            { GetManagedUsersStep.run(GetManagedUsersInput(query, page, pageSize)) },
            { CountManagedUsersStep.run(query) },
        )
        users to count
    }
}
