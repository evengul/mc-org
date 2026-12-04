package app.mcorg.pipeline.world.settings.invitations

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.invitations.CountWorldInvitationsStep
import app.mcorg.pipeline.world.invitations.InvitationStatusFilter
import app.mcorg.pipeline.world.settings.getStatusFromURL
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.templated.settings.invitationHistoryControlOob
import app.mcorg.presentation.utils.getInviteId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*
import kotlinx.html.*
import kotlinx.html.stream.createHTML

suspend fun ApplicationCall.handleCancelInvitation() {
    val worldId = this.getWorldId()
    val invitationId = this.getInviteId()

    handlePipeline(
        // The row leaves by hx-swap="delete"; this redraws the count of past invitations, which
        // the cancelled one has just joined.
        onSuccess = { result ->
            respondHtml(invitationHistoryControlOob(worldId, result.all - result.pending))
        }
    ) {
        cancelInviteStep.run(worldId to invitationId)
        CacheManager.onInviteChanged(invitationId)
        CountWorldInvitationsStep(worldId).run(Unit)
    }
}

private val cancelInviteStep = DatabaseSteps.update<Pair<Int, Int>>(
    sql = SafeSQL.update("UPDATE invites SET status = 'CANCELLED', status_reached_at = NOW() WHERE id = ? AND world_id = ?"),
    parameterSetter = { statement, input ->
        statement.setInt(1, input.second)
        statement.setInt(2, input.first)
    }
)
