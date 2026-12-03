package app.mcorg.presentation.handler

import app.mcorg.pipeline.admin.handleDeleteManagedWorld
import app.mcorg.pipeline.admin.handleGetAdminPage
import app.mcorg.pipeline.admin.handleSearchManagedUsers
import app.mcorg.pipeline.admin.handleSearchManagedWorlds
import app.mcorg.presentation.plugins.AdminPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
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
