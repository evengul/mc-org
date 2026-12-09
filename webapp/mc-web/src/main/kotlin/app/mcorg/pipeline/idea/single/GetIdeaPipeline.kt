package app.mcorg.pipeline.idea.single

import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import app.mcorg.pipeline.idea.schematics.DesignSchematics
import app.mcorg.pipeline.idea.schematics.GetDesignSchematicsStep
import app.mcorg.domain.model.idea.Comment
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionFit
import app.mcorg.pipeline.idea.commonsteps.GetItemFactsStep
import app.mcorg.pipeline.idea.commonsteps.ItemFacts
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.idea.commonsteps.GetIdeaProductionModesStep
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.idea.review.DesignReview
import app.mcorg.pipeline.idea.review.GetDesignReviewStep
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.idea.ideaPage
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.currentUserOrNull
import app.mcorg.presentation.utils.pageUri
import app.mcorg.presentation.utils.respondHtml
import app.mcorg.presentation.utils.signInRedirectUrl
import io.ktor.server.application.*
import java.sql.ResultSet

data class GetCommentsInput(
    val ideaId: Int,
    /** Null signed out (MCO-691), when no comment is "yours". */
    val userId: Int?
)

/**
 * [loadProductionModes] is a test seam: a production-mode read that fails is otherwise
 * impossible to provoke through a real database, and that failure is the case MCO-420 is about.
 */
suspend fun ApplicationCall.handleGetIdea(
    loadProductionModes: (Int) -> Step<Unit, AppFailure.DatabaseError, List<IdeaProductionMode>> =
        ::GetIdeaProductionModesStep,
) {
    val ideaId = this.getIdeaId()
    // Null for someone not signed in (MCO-691); IdeaVisibilityPlugin has let them through only to
    // a shared design.
    val user = currentUserOrNull()

    handlePipeline(
        onSuccess = { page -> respondHtml(ideaPage(user, page, signInHref = signInRedirectUrl(pageUri()))) }
    ) {
        // What a design makes is read like the rest of the page, failure included. Most designs
        // make nothing, so a swallowed failure would render as an empty section that reads as
        // "your rates were never saved" (MCO-420).
        val (idea, comments, materials, productionModes) = parallel(
            { GetIdeaStep.run(ideaId) },
            { GetIdeaCommentsStep.run(GetCommentsInput(ideaId, user?.id)) },
            { GetIdeaMaterialsStep.run(ideaId) },
            { loadProductionModes(ideaId).run(Unit) },
        )
        val itemIds = materials.map { it.itemId }.toSet() +
            productionModes.flatMap { it.rates.keys + it.requirements.keys + it.uses.keys }
        val items = GetItemFactsStep.run(itemIds)
        // IdeaVisibilityPlugin has already decided this reader may see the design, which is what
        // lets the page sign its image URLs (MCO-645).
        val images = GetDesignImagesStep.run(ideaId)
        // The same decision lets it sign the .litematic downloads (MCO-455).
        val schematics = GetDesignSchematicsStep.run(ideaId)

        // What only a signed-in reader, or only the owner, sees. Signed out neither is read: the
        // page names no world and counts no imports (MCO-691).
        // A range not chosen yet (MCO-640) claims no limit, as the import review reads it.
        val versions = idea.worksIn ?: DesignVersions.All
        val isCreator = user != null && idea.createdBy == user.id
        val runWorlds = if (user == null) emptyList() else GetImportWorldsStep.run(user.id)
        // A design that is not public imports only where its creator could take it, or into a
        // world it is shared with (MCO-774) — the import refuses the rest (ValidateImportTargetStep).
        val sharedWorldIds = if (idea.visibility == IdeaVisibility.PUBLIC || isCreator || user == null) null
            else GetSharedWorldIdsStep.run(ideaId)
        // A world in a with-changes range is listed, never hidden (MCO-454); only one outside every range is not.
        val importWorlds = runWorlds
            .filter { sharedWorldIds == null || it.id in sharedWorldIds }
            .map { it.copy(fit = versions.fit(it.version)) }
            .filter { it.fit != VersionFit.OUTSIDE }
        val importedProjects = if (isCreator) CountImportedProjectsStep.run(ideaId) else 0
        val canManage = user != null && (isCreator || user.isSuperAdmin)
        val worldShares = if (canManage) GetWorldSharesStep.run(ideaId to idea.createdBy) else emptyList()
        val reviewing = user != null && !isCreator && user.isIdeaReviewer && idea.visibility == IdeaVisibility.PENDING_REVIEW
        val review = if (canManage || reviewing) GetDesignReviewStep.run(ideaId) else DesignReview.NONE

        DesignPageData(
            idea, comments, materials, productionModes, items, importWorlds, runWorlds.isNotEmpty(), importedProjects, worldShares,
            importLimitedToShares = sharedWorldIds != null,
            images = images,
            schematics = schematics,
            review = review,
        )
    }
}

/** Everything a design's page draws. [importedProjects] is only counted for the owner. */
data class DesignPageData(
    val idea: Idea,
    val comments: List<Comment>,
    val materials: List<IdeaMaterial>,
    val productionModes: List<IdeaProductionMode>,
    val items: Map<String, ItemFacts>,
    /** Worlds the reader runs on a version the design works in. */
    val importWorlds: List<ImportWorld>,
    /** Whether the reader runs any world at all, so an empty select can say which reason it is. */
    val runsAnyWorld: Boolean,
    val importedProjects: Int,
    /** The Sharing block's worlds (MCO-774), read only for someone who sees that block. */
    val worldShares: List<WorldShare> = emptyList(),
    /** Whether [importWorlds] was narrowed to the worlds the design is shared with (MCO-774). */
    val importLimitedToShares: Boolean = false,
    /** Headpiece first, then the gallery (MCO-645). */
    val images: List<DesignImage> = emptyList(),
    /** The .litematic files it keeps, and where they came from (MCO-455). */
    val schematics: DesignSchematics = DesignSchematics.NONE,
    /** Where it stands in review (MCO-311), read for whoever sees Sharing or Review. */
    val review: DesignReview = DesignReview.NONE,
) {
    /** Whether [user] decides on it here: a reviewer, someone else's design, waiting (RV3). */
    fun reviewing(user: TokenProfile): Boolean =
        user.id != idea.createdBy && user.isIdeaReviewer && idea.visibility == IdeaVisibility.PENDING_REVIEW
}

/** One line of an idea's material list. [name] is null when the item is not in the ingested catalog. */
data class IdeaMaterial(
    val itemId: String,
    val name: String?,
    val quantity: Int,
)

/**
 * What an idea costs to build. Written on create and read by the import pipeline, but never shown
 * to the person deciding whether to import it — the whole point of the list.
 *
 * Item names come from the ingested catalog rather than the raw id, so "minecraft:tnt" reads
 * "TNT" and not "Tnt". Names are per-version; any version's name will do for display, so this
 * takes the highest one rather than joining on the idea's version range.
 */
private val GetIdeaMaterialsStep = DatabaseSteps.query<Int, List<IdeaMaterial>>(
    sql = SafeSQL.select("""
                SELECT
                    r.item_id,
                    r.quantity,
                    (
                        SELECT mi.item_name
                        FROM minecraft_items mi
                        WHERE mi.item_id = r.item_id
                        ORDER BY mi.version DESC
                        LIMIT 1
                    ) AS item_name
                FROM idea_item_requirements r
                WHERE r.idea_id = ?
                  -- The idea's base list only. Build-time modes own their own lists (MCO-463,
                  -- V2_61_0) and reading both together would sum four variants of one farm into a
                  -- material list describing none of them. Those lists arrive with the modes, on
                  -- IdeaProductionMode.requirements.
                  AND r.mode_id IS NULL
                ORDER BY r.quantity DESC
            """.trimIndent()),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = { rs ->
        buildList {
            while (rs.next()) {
                add(
                    IdeaMaterial(
                        itemId = rs.getString("item_id"),
                        name = rs.getString("item_name"),
                        quantity = rs.getInt("quantity"),
                    )
                )
            }
        }
    }
)

private val GetIdeaCommentsStep = DatabaseSteps.query<GetCommentsInput, List<Comment>>(
    sql = SafeSQL.select("""
                SELECT 
                    c.id,
                    c.idea_id,
                    c.commenter_id,
                    c.commenter_name,
                    c.content,
                    c.rating,
                    c.likes_count,
                    c.created_at,
                    EXISTS(
                        SELECT 1 
                        FROM idea_comment_likes 
                        WHERE comment_id = c.id AND user_id = ?
                    ) as you_liked
                FROM idea_comments c
                WHERE c.idea_id = ?
                ORDER BY c.created_at DESC
            """.trimIndent()),
    parameterSetter = { statement, input ->
        // For you_liked; NULL matches no like, signed out.
        if (input.userId == null) statement.setNull(1, java.sql.Types.INTEGER) else statement.setInt(1, input.userId)
        statement.setInt(2, input.ideaId) // For filtering comments by idea
    },
    resultMapper = { resultSet ->
        val comments = mutableListOf<Comment>()
        while (resultSet.next()) {
            val comment = resultSet.toComment()
            comments.add(comment)
        }
        comments
    }
)

fun ResultSet.toComment(): Comment {
    val id = getInt("id")
    val ideaId = getInt("idea_id")
    val commenterId = getInt("commenter_id")
    val commenterName = getString("commenter_name")
    val content = getString("content")
    val ratingDecimal = getBigDecimal("rating")
    val rating = ratingDecimal?.toInt()
    val likesCount = getInt("likes_count")
    val createdAt = getTimestamp("created_at").toInstant()
        .atZone(java.time.ZoneId.systemDefault())
    val youLiked = getBoolean("you_liked")

    return when {
        content != null && rating != null -> {
            Comment.RatedTextComment(
                id = id,
                ideaId = ideaId,
                commenterId = commenterId,
                commenterName = commenterName,
                createdAt = createdAt,
                likes = likesCount,
                content = content,
                rating = rating,
                youLiked = youLiked
            )
        }
        content != null && rating == null -> {
            Comment.TextComment(
                id = id,
                ideaId = ideaId,
                commenterId = commenterId,
                commenterName = commenterName,
                createdAt = createdAt,
                likes = likesCount,
                content = content,
                youLiked = youLiked
            )
        }
        content == null && rating != null -> {
            Comment.RatingComment(
                id = id,
                ideaId = ideaId,
                commenterId = commenterId,
                commenterName = commenterName,
                createdAt = createdAt,
                likes = likesCount,
                youLiked = youLiked,
                rating = rating
            )
        }
        else -> throw IllegalStateException("Comment must have either content or rating")
    }
}
