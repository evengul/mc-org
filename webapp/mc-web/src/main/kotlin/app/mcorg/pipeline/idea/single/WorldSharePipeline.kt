package app.mcorg.pipeline.idea.single

import app.mcorg.domain.model.idea.Idea
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.idea.review.DesignReview
import app.mcorg.pipeline.idea.review.GetDesignReviewStep
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.PipelineScope
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.designSharingFragment
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.domain.idea.SharingNeed
import io.ktor.server.application.ApplicationCall

/**
 * One world a design can be shared with, as its creator's Sharing block lists it (MCO-774).
 *
 * [creatorIsMember] is false for a world the creator has left since sharing: the share stays, since
 * the design is theirs, and they can still withdraw it — but not share with it again.
 */
data class WorldShare(
    val worldId: Int,
    val worldName: String,
    val shared: Boolean,
    val creatorIsMember: Boolean,
)

/** Everything the Sharing block draws, read the same way for the page and for each action on it. */
data class SharingState(
    val idea: Idea,
    val needs: List<SharingNeed>,
    val worlds: List<WorldShare>,
    /** Where it stands in review (MCO-311): waiting, or sent back with a reason. */
    val review: DesignReview = DesignReview.NONE,
)

/**
 * PUT /designs/{ideaId}/shares/{worldId} — let a world's members read and import a design.
 *
 * The route carries IdeaOwnerPlugin (only the creator shares their design; a superadmin may edit it,
 * not hand it to a world) and WorldParticipantPlugin (the creator is a member of that world). No
 * MCO-640 list: a world sharing a half-finished design with itself is the point.
 */
suspend fun ApplicationCall.handleShareWithWorld() {
    val ideaId = getIdeaId()
    val worldId = getWorldId()
    respondWithSharing(ideaId) { ShareWithWorldStep.run(ideaId to worldId) }
}

/**
 * DELETE /designs/{ideaId}/shares/{worldId} — withdraw a world share.
 *
 * IdeaOwnerPlugin only. Membership is not asked: a creator who has left the world can still take
 * back what they gave it.
 */
suspend fun ApplicationCall.handleStopSharingWithWorld() {
    val ideaId = getIdeaId()
    val worldId = parameters["worldId"]?.toIntOrNull()
        ?: return defaultHandleError(AppFailure.DatabaseError.NotFound)
    respondWithSharing(ideaId) { StopSharingWithWorldStep.run(ideaId to worldId) }
}

private suspend fun ApplicationCall.respondWithSharing(
    ideaId: Int,
    change: suspend PipelineScope<AppFailure>.() -> Unit,
) {
    val user = getUser()
    handlePipeline(onSuccess = { state: SharingState -> respondHtml(designSharingFragment(state, user)) }) {
        change()
        loadSharingState(ideaId)
    }
}

/** The idea, what sharing it with everyone still needs, and the worlds its creator can share it with. */
suspend fun PipelineScope<AppFailure>.loadSharingState(ideaId: Int): SharingState {
    val idea = GetIdeaStep.run(ideaId)
    return SharingState(
        idea = idea,
        needs = GetIdeaSharingNeedsStep.run(ideaId),
        worlds = GetWorldSharesStep.run(ideaId to idea.createdBy),
        review = GetDesignReviewStep.run(ideaId),
    )
}

/**
 * Sharing twice is a no-op, so a double click or a second tab is not an error.
 *
 * The insert re-checks that the creator is a member of the world. WorldParticipantPlugin is the
 * gate; this keeps the row's own invariant next to the row, since a share is what opens a private
 * design to a whole world, and it holds for any future caller that skips the route.
 */
internal val ShareWithWorldStep = DatabaseSteps.update<Pair<Int, Int>>(
    sql = SafeSQL.insert(
        """
        INSERT INTO idea_shares (idea_id, world_id)
        SELECT i.id, m.world_id
        FROM ideas i
        JOIN world_members m ON m.user_id = i.created_by AND m.world_id = ? AND m.world_role <= 100
        WHERE i.id = ?
        ON CONFLICT DO NOTHING
        """.trimIndent()
    ),
    parameterSetter = { statement, (ideaId, worldId) ->
        statement.setInt(1, worldId)
        statement.setInt(2, ideaId)
    },
)

internal val StopSharingWithWorldStep = DatabaseSteps.update<Pair<Int, Int>>(
    sql = SafeSQL.delete("DELETE FROM idea_shares WHERE idea_id = ? AND world_id = ?"),
    parameterSetter = { statement, (ideaId, worldId) ->
        statement.setInt(1, ideaId)
        statement.setInt(2, worldId)
    },
)

/**
 * Input: the idea and its creator. Every world the creator is a member of (banned is not a member,
 * as in `idea_shared_with`), and every world the idea is shared with, so a share outlives the
 * creator leaving and stays withdrawable.
 */
internal val GetWorldSharesStep = DatabaseSteps.query<Pair<Int, Int>, List<WorldShare>>(
    sql = SafeSQL.select(
        """
        SELECT w.id, w.name,
               s.world_id IS NOT NULL AS shared,
               m.user_id IS NOT NULL AS member
        FROM world w
        LEFT JOIN idea_shares s ON s.world_id = w.id AND s.idea_id = ?
        LEFT JOIN world_members m ON m.world_id = w.id AND m.user_id = ? AND m.world_role <= 100
        WHERE s.world_id IS NOT NULL OR m.user_id IS NOT NULL
        ORDER BY w.name, w.id
        """.trimIndent()
    ),
    parameterSetter = { statement, (ideaId, creatorId) ->
        statement.setInt(1, ideaId)
        statement.setInt(2, creatorId)
    },
    resultMapper = { rs ->
        buildList {
            while (rs.next()) {
                add(
                    WorldShare(
                        worldId = rs.getInt("id"),
                        worldName = rs.getString("name"),
                        shared = rs.getBoolean("shared"),
                        creatorIsMember = rs.getBoolean("member"),
                    )
                )
            }
        }
    },
)

/** The worlds a design is shared with, for limiting where a reader who is not its creator may import it. */
internal val GetSharedWorldIdsStep = DatabaseSteps.query<Int, Set<Int>>(
    sql = SafeSQL.select("SELECT world_id FROM idea_shares WHERE idea_id = ?"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = { rs -> buildSet { while (rs.next()) add(rs.getInt("world_id")) } },
)
