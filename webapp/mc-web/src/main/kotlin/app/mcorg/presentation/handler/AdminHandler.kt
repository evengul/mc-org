package app.mcorg.presentation.handler

import app.mcorg.pipeline.admin.handleDeleteManagedWorld
import app.mcorg.pipeline.admin.handleGetAdminPage
import app.mcorg.pipeline.admin.handleGrantReviewerRole
import app.mcorg.pipeline.admin.handleRemoveReportedFile
import app.mcorg.pipeline.admin.handleRestoreReportedFile
import app.mcorg.pipeline.admin.handleResolveSourceReports
import app.mcorg.pipeline.admin.handleRevokeReviewerRole
import app.mcorg.pipeline.admin.handleSearchManagedUsers
import app.mcorg.pipeline.admin.handleSearchManagedWorlds
import app.mcorg.presentation.plugins.AdminPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

class AdminHandler {
    fun Route.adminRoutes() {
        route("/admin") {
            install(AdminPlugin)
            get {
                call.handleGetAdminPage()
            }
            get("/users/search") {
                call.handleSearchManagedUsers()
            }
            route("/users/{userId}/reviewer") {
                put {
                    call.handleGrantReviewerRole()
                }
                delete {
                    call.handleRevokeReviewerRole()
                }
            }
            // Reported files (MCO-780): restore offers one again, DELETE removes its bytes for good.
            route("/files/{fileId}") {
                post("/restore") {
                    call.handleRestoreReportedFile()
                }
                delete {
                    call.handleRemoveReportedFile()
                }
            }
            // Reported sources (MCO-249): one Resolve closes a whole (version, item, source) line.
            post("/source-reports/resolve") {
                call.handleResolveSourceReports()
            }
            route("/worlds") {
                get("/search") {
                    call.handleSearchManagedWorlds()
                }
                route("/{worldId}") {
                    install(WorldParamPlugin)
                    delete {
                        call.handleDeleteManagedWorld()
                    }
                }
            }
        }
    }
}
