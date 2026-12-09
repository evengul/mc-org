package app.mcorg.pipeline.idea.review

import app.mcorg.pipeline.PipelineScope
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.pipeline.idea.single.GetIdeaSharingNeedsStep
import app.mcorg.pipeline.idea.single.SharingState
import app.mcorg.pipeline.idea.single.loadSharingState
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.handler.respondInPlace
import app.mcorg.presentation.templated.idea.DESIGN_REVIEW_ID
import app.mcorg.presentation.templated.idea.DESIGN_SHARING_ID
import app.mcorg.presentation.templated.idea.ReviewSectionMode
import app.mcorg.presentation.templated.idea.ReviewSectionState
import app.mcorg.presentation.templated.idea.designReviewFragment
import app.mcorg.presentation.templated.idea.designSharingFragment
import app.mcorg.presentation.templated.idea.reviewQueuePage
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/** The parameter a send-back's reason is posted as. */
const val REVIEW_REASON_PARAM = "reason"

/** Long enough for a paragraph, short enough that the callout stays a callout. */
const val REVIEW_REASON_MAX = 1000

/**
 * PATCH /designs/{ideaId}/review — the author submits a private design for review (MCO-311, R1).
 * IdeaOwnerPlugin: submitting is the author's call, not a superadmin's.
 *
 * Like sharing directly, it needs everything on MCO-640's list. The button is only drawn when the
 * list is empty, so a refusal is a design changed in another tab, and the section is drawn again
 * saying what it needs. A design that is no longer private (submitted or shared in another tab)
 * writes nothing and gets the section as it now stands.
 */
suspend fun ApplicationCall.handleSubmitDesignForReview() {
    val ideaId = getIdeaId()
    val user = getUser()

    val needs = when (val result = GetIdeaSharingNeedsStep.process(ideaId)) {
        is Result.Failure -> { defaultHandleError(result.error); return }
        is Result.Success -> result.value
    }
    if (needs.isNotEmpty()) return respondSharingInPlace(ideaId)

    when (val submitted = SubmitDesignForReviewStep.process(ideaId to user.id)) {
        is Result.Failure -> {
            if (submitted.error == AppFailure.DatabaseError.NoIdReturned) return respondSharingInPlace(ideaId)
            defaultHandleError(submitted.error)
        }
        is Result.Success -> handlePipeline(onSuccess = { state: SharingState -> respondHtml(designSharingFragment(state, user)) }) {
            NotifyReviewersStep.run(ideaId to user.id)
            loadSharingState(ideaId)
        }
    }
}

/** PATCH /designs/{ideaId}/review/withdraw — the author takes a waiting design back (R2). */
suspend fun ApplicationCall.handleWithdrawDesignFromReview() {
    val ideaId = getIdeaId()
    val user = getUser()
    when (val result = DecideReviewStep.process(DecideReviewInput(ideaId, user.id, ReviewDecision.WITHDRAWN))) {
        is Result.Failure -> {
            if (result.error == AppFailure.DatabaseError.NoIdReturned) return respondSharingInPlace(ideaId)
            defaultHandleError(result.error)
        }
        is Result.Success -> handlePipeline(onSuccess = { state: SharingState -> respondHtml(designSharingFragment(state, user)) }) {
            loadSharingState(ideaId)
        }
    }
}

/**
 * PATCH /designs/{ideaId}/review/approve — a reviewer puts the design on the hub (RV3).
 * IdeaReviewerPlugin. The list is checked again: approving shares it, and nothing is shared
 * without everything sharing needs.
 */
suspend fun ApplicationCall.handleApproveDesign() {
    val ideaId = getIdeaId()
    val user = getUser()

    val needs = when (val result = GetIdeaSharingNeedsStep.process(ideaId)) {
        is Result.Failure -> { defaultHandleError(result.error); return }
        is Result.Success -> result.value
    }
    if (needs.isNotEmpty()) {
        return respondReviewInPlace(ideaId, ReviewSectionMode.Refused(needs))
    }
    decide(DecideReviewInput(ideaId, user.id, ReviewDecision.APPROVED))
}

/** GET /designs/{ideaId}/review/send-back — the reason field in place of the buttons (RV4). */
suspend fun ApplicationCall.handleGetSendBackForm() = respondReview(getIdeaId(), ReviewSectionMode.SendingBack)

/** GET /designs/{ideaId}/review — the Review section as it stands: what Cancel answers with. */
suspend fun ApplicationCall.handleGetReviewSection() = respondReview(getIdeaId(), ReviewSectionMode.Deciding)

/**
 * POST /designs/{ideaId}/review/send-back — a reviewer sends it back to private with a reason
 * (RV4). The reason is required: it is the only thing the author gets.
 */
suspend fun ApplicationCall.handleSendBackDesign() {
    val ideaId = getIdeaId()
    val user = getUser()
    val reason = receiveParameters()[REVIEW_REASON_PARAM]?.trim().orEmpty()
    val refusal = when {
        reason.isEmpty() -> "Say what to change, so the author can fix it."
        reason.length > REVIEW_REASON_MAX -> "Keep it under $REVIEW_REASON_MAX characters."
        else -> null
    }
    if (refusal != null) {
        return defaultHandleError(AppFailure.customValidationError(REVIEW_REASON_PARAM, refusal))
    }
    decide(DecideReviewInput(ideaId, user.id, ReviewDecision.SENT_BACK, reason))
}

/** GET /designs/review — the queue (RV2). IdeaReviewerPlugin. */
suspend fun ApplicationCall.handleGetReviewQueue() {
    val user = getUser()
    handlePipeline(onSuccess = { queue -> respondHtml(reviewQueuePage(user, queue)) }) {
        GetReviewQueueStep.run(user.id)
    }
}

private suspend fun ApplicationCall.decide(input: DecideReviewInput) {
    when (val result = DecideReviewStep.process(input)) {
        is Result.Failure -> {
            // Decided in another tab, or withdrawn meanwhile: say how it stands now.
            if (result.error == AppFailure.DatabaseError.NoIdReturned) {
                return respondReviewInPlace(input.ideaId, ReviewSectionMode.Deciding)
            }
            defaultHandleError(result.error)
        }
        is Result.Success -> respondReview(input.ideaId, ReviewSectionMode.Deciding) {
            NotifyAuthorOfDecisionStep.run(input.ideaId to input.decision)
        }
    }
}

private suspend fun ApplicationCall.respondReview(
    ideaId: Int,
    mode: ReviewSectionMode,
    before: suspend PipelineScope<AppFailure>.() -> Unit = {},
) {
    handlePipeline(onSuccess = { state: ReviewSectionState -> respondHtml(designReviewFragment(state)) }) {
        before()
        loadReviewSection(ideaId, mode)
    }
}

private suspend fun ApplicationCall.respondReviewInPlace(ideaId: Int, mode: ReviewSectionMode) {
    handlePipeline(onSuccess = { state: ReviewSectionState ->
        respondInPlace(designReviewFragment(state), target = "#$DESIGN_REVIEW_ID")
    }) {
        loadReviewSection(ideaId, mode)
    }
}

private suspend fun ApplicationCall.respondSharingInPlace(ideaId: Int) {
    val user = getUser()
    handlePipeline(onSuccess = { state: SharingState ->
        respondInPlace(designSharingFragment(state, user), target = "#$DESIGN_SHARING_ID")
    }) {
        loadSharingState(ideaId)
    }
}

private suspend fun PipelineScope<AppFailure>.loadReviewSection(ideaId: Int, mode: ReviewSectionMode) =
    ReviewSectionState(GetIdeaStep.run(ideaId), GetDesignReviewStep.run(ideaId), mode)
