package app.mcorg.presentation.templated.idea

import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.model.idea.Comment
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.single.IdeaMaterial
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxPut
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import java.util.Locale
import kotlinx.html.stream.createHTML
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.progressBar
import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.templated.utils.label
import app.mcorg.presentation.templated.utils.toPrettyEnumName
import kotlinx.html.*
import kotlin.math.min

fun ideaPage(
    user: TokenProfile,
    idea: Idea,
    comments: List<Comment>,
    materials: List<IdeaMaterial> = emptyList(),
    productionModes: List<IdeaProductionMode> = emptyList(),
): String = pageShell(
    pageTitle = idea.name,
    user = user,
) {
    appHeader(user = user, back = HeaderBack("/designs", "Designs")) {
        link("Designs", "/designs").current(idea.name)
    }
    main {
        container {
            div("idea-detail") {
                ideaDetailHeader(user, idea, sharingNeedsOf(idea, materials, productionModes))
                ideaDetailFields(idea)
                ideaProductionModes(productionModes)
                ideaMaterialList(materials, productionModes)
                ideaRatingDistribution(idea, comments)
                ideaCommentsSection(user, idea, comments)
            }
        }
    }
}

/**
 * What this design still needs before it can be shared, from what the page has already read.
 * Materials count from the base list or a build-time variant's own (MCO-463).
 */
private fun sharingNeedsOf(
    idea: Idea,
    materials: List<IdeaMaterial>,
    productionModes: List<IdeaProductionMode>,
): List<SharingNeed> = sharingNeeds(
    hasMaterials = materials.isNotEmpty() || productionModes.any { it.isBuildTime && it.requirements.isNotEmpty() },
    hasVersionRange = idea.worksInVersionRange != null,
    hasCredit = idea.author != null,
)

private fun FlowContent.ideaDetailHeader(user: TokenProfile, idea: Idea, needs: List<SharingNeed>) {
    section("idea-detail__header") {
        val canManage = user.id == idea.createdBy || user.isSuperAdmin
        pageHeading(
            idea.name,
            // An unrated design has no stars, and so no separator for them.
            listOf(
                // A credit nobody has given yet is left out, not guessed (MCO-640).
                idea.author?.creditAtLineStart().orEmpty(),
                idea.createdAt.formatAsRelative(),
                "★".repeat(min(idea.rating.average.toInt().coerceAtLeast(0), 5)),
            ).filter { it.isNotEmpty() }.joinToString(" · "),
            actions = if (!canManage) null else {
                {
                // A plain link, with no confirm: editing changes nothing until Save, and the design
                // stays visible to everyone throughout (MCO-640).
                linkButton(ButtonVariant.GHOST, href = Link.Ideas.single(idea.id) + "/edit", small = true) {
                    +"Edit"
                }
                // Only the creator may delete (IdeaOwnerPlugin); a superadmin may edit
                // (IdeaEditorPlugin), but not delete.
                if (user.id == idea.createdBy) {
                    dangerButton(small = true) {
                        hxDeleteWithConfirm(
                            url = Link.Ideas.single(idea.id),
                            title = "Delete design",
                            description = "Projects imported from this design are not affected.",
                            warning = "⚠ The design \"${idea.name}\" along with ratings and comments will be permanently deleted.",
                            confirmLabel = "Delete",
                            confirmText = idea.name
                        )
                        hxSwap("none")
                        +"Delete"
                    }
                }
                }
            },
        )

        // No Private badge here: whether the design is shared is the visibility control's to say,
        // and Share / Make private swap only that control — a badge beside it went stale (MCO-640).
        div("idea-detail__badges") {
            span("badge") { +idea.category.label() }
            // Unanswered is no badge, rather than a default nobody chose (MCO-447, MCO-640).
            idea.difficulty?.let { span("badge") { +it.toPrettyEnumName() } }
            idea.worksInVersionRange?.let { span("badge") { +it.toString() } }
            idea.labels.forEach { label ->
                span("badge") { +label }
            }
        }

        p("idea-detail__description") { +idea.description }

        div("idea-detail__actions") {
            ideaVisibilityControl(idea, user, needs)
            ideaFavouriteButton(idea.id, idea.favouritesCount)
            primaryButton {
                hxGet(Link.Ideas.single(idea.id) + "/import/select")
                hxSwap("outerHTML")
                type = ButtonType.button
                +"Import to world"
            }
        }
    }
}

private fun FlowContent.ideaFavouriteButton(ideaId: Int, count: Int) {
    ghostButton { favouriteButtonContent(ideaId, count) }
}

/** What the toggle answers with: the same button, so it can be clicked again. */
fun ideaFavouriteButtonFragment(ideaId: Int, count: Int): String =
    createHTML().button(classes = buttonClasses(ButtonVariant.GHOST)) { favouriteButtonContent(ideaId, count) }

private fun BUTTON.favouriteButtonContent(ideaId: Int, count: Int) {
    id = "idea-favorite-button"
    hxPut(Link.Ideas.single(ideaId) + "/favourite")
    hxTarget("#idea-favorite-button")
    hxSwap("outerHTML")
    +"♥ Favourite ($count)"
}

private fun FlowContent.ideaRatingDistribution(idea: Idea, comments: List<Comment>) {
    section("idea-detail__ratings") {
        id = "idea-rating-distribution"
        ratingDistributionContent(idea.rating.total, idea.rating.average, getRatingCounts(comments))
    }
}

fun ideaRatingDistributionOob(total: Int, average: Double, countPerStar: Map<Int, Int>): String =
    createHTML().section("idea-detail__ratings") {
        id = "idea-rating-distribution"
        hxOutOfBands("outerHTML")
        ratingDistributionContent(total, average, countPerStar)
    }

private fun SECTION.ratingDistributionContent(total: Int, average: Double, countPerStar: Map<Int, Int>) {
    sectionHeading("Rating distribution")
    if (total == 0) {
        p("idea-detail__section-subtitle") { +"Be the first to rate this design" }
    } else {
        div("idea-ratings-layout") {
            div("idea-ratings__summary") {
                p("idea-ratings__average") { +"${"%.1f".format(Locale.ROOT, average)}" }
                p { +"${"★".repeat(min(average.toInt().coerceAtLeast(0), 5))}" }
                p("idea-ratings__count") { +"$total rating${if (total != 1) "s" else ""}" }
            }
            div("idea-ratings__bars") {
                for (i in 5 downTo 1) {
                    div("idea-ratings__bar-row") {
                        span("idea-ratings__bar-label") { +"$i ★" }
                        val count = countPerStar[i] ?: 0
                        val pct = (count * 100) / total
                        progressBar(current = count, total = total)
                        span("idea-ratings__bar-pct") { +"$pct%" }
                    }
                }
            }
        }
    }
}

private fun FlowContent.ideaCommentsSection(user: TokenProfile, idea: Idea, comments: List<Comment>) {
    section("idea-detail__comments") {
        sectionHeading("Comments and ratings")
        p("idea-detail__section-subtitle") { +"Share your thoughts and rate this design" }

        div {
            id = "idea-comment-input-section"
            if (comments.any { it.commenterId == user.id }) {
                p("idea-detail__section-subtitle") { +"You have already commented on this design." }
            } else {
                ideaCommentForm(idea.id)
            }
        }

        ul("idea-comments-list") {
            id = "idea-comments-list"
            comments.forEach { comment ->
                li {
                    ideaCommentItem(comment, canDelete = canDeleteComment(user, idea.createdBy, comment))
                }
            }
        }
    }
}

private fun FlowContent.ideaCommentForm(ideaId: Int) {
    form {
        classes = setOf("idea-comment-form")
        encType = FormEncType.applicationXWwwFormUrlEncoded
        hxPost(Link.Ideas.single(ideaId) + "/comments")
        hxTarget("#idea-comments-list")
        hxSwap("afterbegin")
        hxOnSuccess("this.reset(); document.getElementById('idea-comment-reset-rating-button').classList.add('idea-comment-reset--hidden');")

        div("idea-comment-form__rating") {
            span("idea-detail__section-subtitle") { +"Rating (optional)" }
            div("idea-rating-stars") {
                for (i in 5 downTo 1) {
                    radioInput {
                        id = "idea-rating-input-$i"
                        classes += "idea-rating-input"
                        name = "rating"
                        value = "$i"
                        onClick = "document.getElementById('idea-comment-reset-rating-button').classList.remove('idea-comment-reset--hidden');"
                    }
                    label {
                        classes += "idea-rating-label"
                        htmlFor = "idea-rating-input-$i"
                        +"★"
                    }
                }
            }
            ghostButton(small = true, classes = "idea-comment-reset--hidden") {
                id = "idea-comment-reset-rating-button"
                type = ButtonType.button
                onClick = "document.querySelectorAll('.idea-rating-input').forEach(i => i.checked = false); this.classList.add('idea-comment-reset--hidden');"
                +"Reset"
            }
        }

        textArea(classes = "form-control idea-comment-form__textarea") {
            id = "idea-comment-input-textarea"
            placeholder = "Add a comment… (optional)"
            name = "content"
        }

        div("idea-comment-form__footer") {
            primaryButton {
                type = ButtonType.submit
                +"Post"
            }
        }
    }
}

fun ideaCommentFormOob(ideaId: Int): String =
    createHTML().div {
        id = "idea-comment-input-section"
        hxOutOfBands("outerHTML")
        ideaCommentForm(ideaId)
    }

fun ideaAlreadyCommentedOob(): String =
    createHTML().div {
        id = "idea-comment-input-section"
        hxOutOfBands("outerHTML")
        p("idea-detail__section-subtitle") { +"You have already commented on this design." }
    }

/** Mirrors IdeaCommentAuthorPlugin: the commenter, the design's creator, or a superadmin. */
fun canDeleteComment(user: TokenProfile, ideaCreatedBy: Int, comment: Comment): Boolean =
    comment.commenterId == user.id || ideaCreatedBy == user.id || user.isSuperAdmin

fun LI.ideaCommentItem(comment: Comment, canDelete: Boolean) {
    id = "idea-comment-${comment.id}"
    classes += "idea-comment"
    div("idea-comment__header") {
        div("idea-comment__author-row") {
            span("idea-comment__author") { +comment.commenterName }
            when (comment) {
                is Comment.RatedTextComment -> comment.rating
                is Comment.RatingComment -> comment.rating
                is Comment.TextComment -> null
            }?.let { rating ->
                span("idea-comment__rating") { +" · $rating ★" }
            }
        }
        p("idea-comment__date") { +comment.createdAt.formatAsRelative() }
    }
    when (comment) {
        is Comment.TextComment -> comment.content
        is Comment.RatingComment -> null
        is Comment.RatedTextComment -> comment.content
    }?.let { content ->
        p("idea-comment__content") { +content }
    }
    div("idea-comment__actions") {
        if (canDelete) {
            ghostButton(small = true) {
                hxDeleteWithConfirm(
                    url = Link.Ideas.single(comment.ideaId) + "/comments/${comment.id}",
                    title = "Delete comment",
                    confirmLabel = "Delete",
                    description = "The comment is deleted for everyone.",
                    warning = ""
                )
                hxTarget("#idea-comment-${comment.id}")
                hxSwap("delete")
                +"Delete"
            }
        }
    }
}

private fun getRatingCounts(comments: List<Comment>): Map<Int, Int> {
    val counts = (1..5).associateWith { 0 }.toMutableMap()
    comments.forEach { comment ->
        val rating = when (comment) {
            is Comment.RatingComment -> comment.rating
            is Comment.RatedTextComment -> comment.rating
            is Comment.TextComment -> null
        }
        if (rating != null && rating in 1..5) {
            counts[rating] = (counts[rating] ?: 0) + 1
        }
    }
    return counts
}
