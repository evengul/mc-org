package app.mcorg.pipeline.idea.review

import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.IDEA_REVIEWER_ROLE
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import kotlinx.serialization.json.Json
import java.sql.Timestamp
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Where a design stands in review (MCO-311), as its page draws it.
 *
 * [open] is the submission waiting for a decision. [sentBack] is the last decision when it was a
 * send-back and nothing has been submitted since: its reason stays on the author's page until they
 * submit again. A withdrawal or an approval after it clears it.
 */
data class DesignReview(
    val creatorName: String?,
    val open: OpenReview?,
    val sentBack: SentBack?,
    val timesSentBack: Int,
) {
    companion object {
        val NONE = DesignReview(creatorName = null, open = null, sentBack = null, timesSentBack = 0)
    }
}

data class OpenReview(val submittedAt: ZonedDateTime)

data class SentBack(val reason: String, val decidedAt: ZonedDateTime) {
    // The reason is user-authored text (mc-web CLAUDE.md, secret-bearing types).
    override fun toString(): String = "SentBack(reason=${app.mcorg.logging.redacted(reason)}, decidedAt=$decidedAt)"
}

/** A reviewer's two answers, and where each leaves the design. */
enum class ReviewDecision(val visibility: IdeaVisibility) {
    APPROVED(IdeaVisibility.PUBLIC),
    SENT_BACK(IdeaVisibility.PRIVATE),
    WITHDRAWN(IdeaVisibility.PRIVATE),
}

val GetDesignReviewStep = DatabaseSteps.query<Int, DesignReview>(
    sql = SafeSQL.select(
        """
        SELECT
            (SELECT mp.username FROM minecraft_profiles mp WHERE mp.user_id = i.created_by LIMIT 1) AS creator_name,
            o.submitted_at AS open_at,
            d.decision AS last_decision, d.reason AS last_reason, d.decided_at AS last_decided_at,
            (SELECT COUNT(*) FROM idea_reviews c WHERE c.idea_id = i.id AND c.decision = 'SENT_BACK') AS times_sent_back
        FROM ideas i
        LEFT JOIN idea_reviews o ON o.idea_id = i.id AND o.decided_at IS NULL
        LEFT JOIN LATERAL (
            SELECT r.decision, r.reason, r.decided_at
            FROM idea_reviews r
            WHERE r.idea_id = i.id AND r.decided_at IS NOT NULL
            ORDER BY r.decided_at DESC, r.id DESC
            LIMIT 1
        ) d ON TRUE
        WHERE i.id = ?
        """.trimIndent()
    ),
    parameterSetter = { st, ideaId -> st.setInt(1, ideaId) },
    resultMapper = { rs ->
        if (!rs.next()) DesignReview.NONE else {
            val open = rs.getTimestamp("open_at")?.let { OpenReview(it.utc()) }
            val sentBack = if (open == null && rs.getString("last_decision") == ReviewDecision.SENT_BACK.name) {
                SentBack(rs.getString("last_reason"), rs.getTimestamp("last_decided_at").utc())
            } else null
            DesignReview(rs.getString("creator_name"), open, sentBack, rs.getInt("times_sent_back"))
        }
    },
)

/**
 * PRIVATE → PENDING_REVIEW, and the open review row, in one statement: nothing is written unless
 * the design is private now, so a second tab's submit or a race with a share returns no id.
 * Input: (ideaId, submittedBy).
 */
val SubmitDesignForReviewStep = DatabaseSteps.update<Pair<Int, Int>>(
    sql = SafeSQL.with(
        """
        WITH moved AS (
            UPDATE ideas SET visibility = 'PENDING_REVIEW', updated_at = NOW()
            WHERE id = ? AND visibility = 'PRIVATE'
            RETURNING id
        )
        INSERT INTO idea_reviews (idea_id, submitted_by)
        SELECT id, ? FROM moved
        RETURNING idea_id
        """.trimIndent()
    ),
    parameterSetter = { st, (ideaId, userId) ->
        st.setInt(1, ideaId)
        st.setInt(2, userId)
    },
)

data class DecideReviewInput(
    val ideaId: Int,
    val decidedBy: Int,
    val decision: ReviewDecision,
    /** Required for [ReviewDecision.SENT_BACK] (a CHECK holds it), null otherwise. */
    val reason: String? = null,
) {
    override fun toString(): String =
        "DecideReviewInput(ideaId=$ideaId, decidedBy=$decidedBy, decision=$decision, reason=${reason?.let { app.mcorg.logging.redacted(it) }})"
}

/**
 * Closes the open review and moves the design out of PENDING_REVIEW, in one statement. No open
 * review (decided in another tab, withdrawn meanwhile) writes nothing and returns no id.
 */
val DecideReviewStep = DatabaseSteps.update<DecideReviewInput>(
    sql = SafeSQL.with(
        """
        WITH closed AS (
            UPDATE idea_reviews SET decided_at = NOW(), decided_by = ?, decision = ?, reason = ?
            WHERE idea_id = ? AND decided_at IS NULL
            RETURNING idea_id
        )
        UPDATE ideas SET visibility = ?, updated_at = NOW()
        WHERE id IN (SELECT idea_id FROM closed) AND visibility = 'PENDING_REVIEW'
        RETURNING id
        """.trimIndent()
    ),
    parameterSetter = { st, input ->
        st.setInt(1, input.decidedBy)
        st.setString(2, input.decision.name)
        st.setString(3, input.reason)
        st.setInt(4, input.ideaId)
        st.setString(5, input.decision.visibility.name)
    },
)

/**
 * Tells every reviewer but the author that a design is waiting (MCO-311). Nothing in the app shows
 * `notifications` yet: the rows are written for the inbox that will, and reviewers are told today
 * by the line on Designs. Input: (ideaId, submittedBy).
 */
val NotifyReviewersStep = DatabaseSteps.update<Pair<Int, Int>>(
    sql = SafeSQL.insert(
        """
        INSERT INTO notifications (user_id, title, description, type, link)
        SELECT DISTINCT r.user_id,
               'A design is waiting for review',
               (SELECT name FROM ideas WHERE id = ?) || ' was submitted for review.',
               'idea_submitted',
               '/designs/' || ?
        FROM global_user_roles r
        WHERE r.role IN (?, 'superadmin') AND r.is_active
          AND (r.expires_at IS NULL OR r.expires_at > CURRENT_TIMESTAMP)
          AND r.user_id <> ?
        """.trimIndent()
    ),
    parameterSetter = { st, (ideaId, submittedBy) ->
        st.setInt(1, ideaId)
        st.setInt(2, ideaId)
        st.setString(3, IDEA_REVIEWER_ROLE)
        st.setInt(4, submittedBy)
    },
)

/** Tells the author what a reviewer decided. Input: (ideaId, decision). */
val NotifyAuthorOfDecisionStep = DatabaseSteps.update<Pair<Int, ReviewDecision>>(
    sql = SafeSQL.insert(
        """
        INSERT INTO notifications (user_id, title, description, type, link)
        SELECT i.created_by,
               CASE WHEN ? = 'APPROVED' THEN 'Your design is shared' ELSE 'A reviewer sent your design back' END,
               CASE WHEN ? = 'APPROVED' THEN i.name || ' is on the community hub.'
                    ELSE i.name || ' needs changes before it is shared. The reason is on its page.' END,
               CASE WHEN ? = 'APPROVED' THEN 'idea_approved' ELSE 'idea_sent_back' END,
               '/designs/' || i.id
        FROM ideas i
        WHERE i.id = ?
        """.trimIndent()
    ),
    parameterSetter = { st, (ideaId, decision) ->
        st.setString(1, decision.name)
        st.setString(2, decision.name)
        st.setString(3, decision.name)
        st.setInt(4, ideaId)
    },
)

/** A design in the review queue (board RV2). */
data class QueuedDesign(
    val id: Int,
    val name: String,
    val category: IdeaCategory,
    val versions: DesignVersions?,
    val author: Author?,
    val submittedAt: ZonedDateTime,
    val timesSentBack: Int,
    val materialCount: Int,
    val itemCount: Long,
)

private val json = Json { ignoreUnknownKeys = true }

/**
 * Every design waiting for review except the reviewer's own, oldest first, so nothing waits behind
 * newer work. Input: the reviewer's id.
 */
val GetReviewQueueStep = DatabaseSteps.query<Int, List<QueuedDesign>>(
    sql = SafeSQL.select(
        """
        SELECT i.id, i.name, i.category, i.minecraft_version_range::text AS minecraft_version_range,
               i.author::text AS author, o.submitted_at,
               (SELECT COUNT(*) FROM idea_reviews c WHERE c.idea_id = i.id AND c.decision = 'SENT_BACK') AS times_sent_back,
               req.material_count, req.item_count
        FROM ideas i
        JOIN idea_reviews o ON o.idea_id = i.id AND o.decided_at IS NULL
        LEFT JOIN LATERAL (
            SELECT COUNT(*) AS material_count, COALESCE(SUM(r.quantity), 0) AS item_count
            FROM idea_item_requirements r
            WHERE r.idea_id = i.id AND r.mode_id IS NULL
        ) req ON TRUE
        WHERE i.visibility = 'PENDING_REVIEW' AND i.is_active AND i.created_by <> ?
        ORDER BY o.submitted_at, i.id
        """.trimIndent()
    ),
    parameterSetter = { st, reviewerId -> st.setInt(1, reviewerId) },
    resultMapper = { rs ->
        buildList {
            while (rs.next()) {
                add(
                    QueuedDesign(
                        id = rs.getInt("id"),
                        name = rs.getString("name"),
                        category = IdeaCategory.valueOf(rs.getString("category")),
                        versions = DesignVersionsJson.decodeOrNull(rs.getString("minecraft_version_range")),
                        author = rs.getString("author")?.let { json.decodeFromString(Author.serializer(), it) },
                        submittedAt = rs.getTimestamp("submitted_at").utc(),
                        timesSentBack = rs.getInt("times_sent_back"),
                        materialCount = rs.getInt("material_count"),
                        itemCount = rs.getLong("item_count"),
                    )
                )
            }
        }
    },
)

/** How many designs wait for this reviewer: the queue's length, for the line on Designs (RV1). */
val CountReviewQueueStep = DatabaseSteps.query<Int, Int>(
    sql = SafeSQL.select(
        """
        SELECT COUNT(*) FROM ideas i
        WHERE i.visibility = 'PENDING_REVIEW' AND i.is_active AND i.created_by <> ?
        """.trimIndent()
    ),
    parameterSetter = { st, reviewerId -> st.setInt(1, reviewerId) },
    resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 },
)

private fun Timestamp.utc(): ZonedDateTime = toInstant().atZone(ZoneOffset.UTC)
