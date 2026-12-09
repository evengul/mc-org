package app.mcorg.presentation.templated.idea

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.idea.review.DesignReview
import app.mcorg.pipeline.idea.review.REVIEW_REASON_MAX
import app.mcorg.pipeline.idea.review.REVIEW_REASON_PARAM
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.sectionHeading
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormEncType
import kotlinx.html.SECTION
import kotlinx.html.b
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.stream.createHTML
import kotlinx.html.textArea
import java.time.format.DateTimeFormatter
import java.util.Locale

const val DESIGN_REVIEW_ID = "design-review"

/** What the Review section shows: the two answers, the reason field, or why it can't be approved. */
sealed interface ReviewSectionMode {
    data object Deciding : ReviewSectionMode
    data object SendingBack : ReviewSectionMode
    data class Refused(val needs: List<SharingNeed>) : ReviewSectionMode
}

data class ReviewSectionState(val idea: Idea, val review: DesignReview, val mode: ReviewSectionMode)

/**
 * A waiting design as a reviewer opens it (MCO-311, boards RV3 and RV4): the page as anyone sees
 * it, with this section where its owner's Sharing would be. Every answer swaps the whole section,
 * so what it says about the design is never left stale.
 */
internal fun FlowContent.designReview(state: ReviewSectionState) {
    section(SECTION_CLASSES) {
        id = DESIGN_REVIEW_ID
        reviewContent(state)
    }
}

fun designReviewFragment(state: ReviewSectionState): String =
    createHTML().section(SECTION_CLASSES) {
        id = DESIGN_REVIEW_ID
        reviewContent(state)
    }

private const val SECTION_CLASSES = "design-page__block design-page__block--sharing design-sharing design-review"

private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

private fun SECTION.reviewContent(state: ReviewSectionState) {
    val (idea, review, mode) = state
    val author = review.creatorName ?: "The author"
    sectionHeading("Review", classes = "design-page__heading")
    when (idea.visibility) {
        IdeaVisibility.PUBLIC -> p("design-sharing__state") {
            b { +"Shared with the community." }
            +" Everyone on Seam can find and import it."
        }

        IdeaVisibility.PRIVATE -> p("design-sharing__state") {
            if (review.sentBack != null) {
                b { +"Sent back." }
                +" $author sees your reason on the design's page."
            } else {
                b { +"Private." }
                +" It is no longer waiting for review."
            }
        }

        IdeaVisibility.PENDING_REVIEW -> {
            p("design-sharing__state") {
                b { +"Waiting for review." }
                val submitted = review.open?.submittedAt?.let { " on ${it.format(DATE)}" }.orEmpty()
                +" $author submitted it$submitted."
                when (review.timesSentBack) {
                    0 -> {}
                    1 -> +" It was sent back once before."
                    else -> +" It was sent back ${review.timesSentBack} times before."
                }
            }
            when (mode) {
                ReviewSectionMode.SendingBack -> sendBackForm(idea.id, author)
                is ReviewSectionMode.Refused -> {
                    p("design-sharing__state") { +sharingNeedsSentence(mode.needs) }
                    decisionButtons(idea.id)
                }
                ReviewSectionMode.Deciding -> decisionButtons(idea.id)
            }
        }
    }
}

private fun FlowContent.decisionButtons(ideaId: Int) {
    div("design-sharing__actions") {
        secondaryButton {
            type = ButtonType.button
            hxPatch(Link.Ideas.single(ideaId) + "/review/approve")
            hxTarget("#$DESIGN_REVIEW_ID")
            hxSwap("outerHTML")
            +"Approve and share"
        }
        ghostButton {
            type = ButtonType.button
            hxGet(Link.Ideas.single(ideaId) + "/review/send-back")
            hxTarget("#$DESIGN_REVIEW_ID")
            hxSwap("outerHTML")
            +"Send back"
        }
    }
}

/** RV4: one field in place of the buttons. Required, since it is all the author gets. */
private fun FlowContent.sendBackForm(ideaId: Int, author: String) {
    form(classes = "design-review__form") {
        encType = FormEncType.applicationXWwwFormUrlEncoded
        hxPost(Link.Ideas.single(ideaId) + "/review/send-back")
        hxTarget("#$DESIGN_REVIEW_ID")
        hxSwap("outerHTML")
        label("form-label") {
            htmlFor = "design-review-reason"
            +"What should change"
        }
        textArea(classes = "form-control design-review__reason") {
            id = "design-review-reason"
            name = REVIEW_REASON_PARAM
            attributes["maxlength"] = REVIEW_REASON_MAX.toString()
            attributes["aria-describedby"] = "design-review-reason-hint"
        }
        fieldError(REVIEW_REASON_PARAM)
        p("form-help-text") {
            id = "design-review-reason-hint"
            +"$author sees this on the design's page."
        }
        div("design-sharing__actions") {
            secondaryButton {
                type = ButtonType.submit
                +"Send back"
            }
            ghostButton {
                type = ButtonType.button
                hxGet(Link.Ideas.single(ideaId) + "/review")
                hxTarget("#$DESIGN_REVIEW_ID")
                hxSwap("outerHTML")
                +"Cancel"
            }
        }
    }
}
