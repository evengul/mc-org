package app.mcorg.pipeline.admin

import app.mcorg.pipeline.Quadruple
import app.mcorg.pipeline.admin.commonsteps.*
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.storage.GetOpenFileReportsStep
import app.mcorg.pipeline.resources.GetOpenSourceReportGroupsStep
import app.mcorg.presentation.templated.admin.adminPage
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*

suspend fun ApplicationCall.handleGetAdminPage() {
    val user = getUser()

    handlePipeline(
        onSuccess = { (counts, reports) ->
            val (fileReports, sourceReports) = reports
            val (users, userCount, worlds, worldCount) = counts
            respondHtml(adminPage(
                user,
                users,
                worlds,
                userCount,
                worldCount,
                fileReports,
                sourceReports,
            ))
        },
    ) {
        val fileReports = GetOpenFileReportsStep.run(Unit)
        val sourceReports = GetOpenSourceReportGroupsStep.run(Unit)
        val (users, userCount, worlds, worldCount) = parallel(
            { GetManagedUsersStep.run(GetManagedUsersInput()) },
            { CountManagedUsersStep.run("") },
            { GetManagedWorldsStep.run(GetManagedWorldsInput()) },
            { CountManagedWorldsStep.run("") },
        )
        Quadruple(users, userCount, worlds, worldCount) to (fileReports to sourceReports)
    }
}
