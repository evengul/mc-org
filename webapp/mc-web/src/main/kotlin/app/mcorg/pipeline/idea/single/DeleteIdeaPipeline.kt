package app.mcorg.pipeline.idea.single

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.images.GetDesignImageFilesStep
import app.mcorg.pipeline.idea.schematics.GetDesignSchematicFilesStep
import app.mcorg.pipeline.idea.images.deleteFiles
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.utils.clientRedirect
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import io.ktor.server.application.*
import org.slf4j.LoggerFactory

suspend fun ApplicationCall.handleDeleteIdea() {
    val ideaId = this.getIdeaId()
    val userId = this.getUser().id

    handlePipeline(
        onSuccess = { imageFiles ->
            // The design is gone whatever happens here; a file left behind is one nothing shows
            // any more, and the stored_file row is still there for a cleanup to find.
            if (deleteFiles(imageFiles) is Result.Failure) {
                logger.error("Could not delete every file of deleted design {}", ideaId)
            }
            clientRedirect(Link.Ideas.to)
        }
    ) {
        // Read before the delete: it cascades to the image rows, which are the only record of
        // which stored files were this design's (MCO-645, and its .litematic files, MCO-455).
        val imageFiles = GetDesignImageFilesStep.run(ideaId) + GetDesignSchematicFilesStep.run(ideaId)
        val deleted = DeleteIdeaStep.run(ideaId to userId)
        CacheManager.onIdeaDeleted(ideaId)
        // Only a design that is gone gives up its files: deleting them under a design that is still
        // there would leave it with broken images.
        if (deleted > 0) imageFiles else emptyList()
    }
}

private val logger = LoggerFactory.getLogger("DeleteIdeaPipeline")

/**
 * Scoped by `created_by` as well as `id`. [app.mcorg.presentation.plugins.IdeaOwnerPlugin] on the
 * route is the authorization; this is the belt to its braces, so a design is never deleted by
 * someone else even if that plugin is one day dropped from the route tree.
 */
private val DeleteIdeaStep = DatabaseSteps.update<Pair<Int, Int>>(
    sql = SafeSQL.delete("DELETE FROM ideas WHERE id = ? AND created_by = ?"),
    parameterSetter = { ps, (ideaId, userId) ->
        ps.setInt(1, ideaId)
        ps.setInt(2, userId)
    }
)
