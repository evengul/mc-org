package app.mcorg.pipeline.admin

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.world.DeleteWorldStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondEmptyHtml
import io.ktor.server.application.ApplicationCall

/**
 * A superadmin deletes a world from the admin page, member or not: the route sits under
 * `AdminPlugin`, not `WorldOwnerPlugin`. The empty answer lets the row's `hx-swap="delete"` remove it.
 */
suspend fun ApplicationCall.handleDeleteManagedWorld() {
    val worldId = this.getWorldId()

    handlePipeline(onSuccess = { respondEmptyHtml() }) {
        DeleteWorldStep.run(worldId)
        CacheManager.onWorldDeleted(worldId)
    }
}
