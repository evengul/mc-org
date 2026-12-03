package app.mcorg.pipeline.world

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.utils.clientRedirect
import app.mcorg.presentation.utils.getWorldId
import io.ktor.server.application.*

suspend fun ApplicationCall.handleDeleteWorld() {
    val worldId = this.getWorldId()

    handlePipeline(
        onSuccess = { clientRedirect(Link.Worlds.to) }
    ) {
        DeleteWorldStep.run(worldId)
        CacheManager.onWorldDeleted(worldId)
    }
}

internal val DeleteWorldStep = DatabaseSteps.update<Int>(
    sql = SafeSQL.delete("DELETE FROM world WHERE id = ?"),
    parameterSetter = { statement, worldId ->
        statement.setInt(1, worldId)
    }
)