package app.mcorg.pipeline.resources

import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.TagMemberRanking
import app.mcorg.engine.plan.UnitCostModel
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.pipeline.Result
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.templated.dsl.pages.RecommendedAnswer
import app.mcorg.presentation.templated.dsl.pages.bulkAnswerControl
import app.mcorg.presentation.templated.dsl.pages.bulkAnswerToastDismissal
import app.mcorg.presentation.templated.dsl.pages.bulkAnswerUndoToast
import app.mcorg.presentation.templated.dsl.pages.foldedAttentionQuestions
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.handler.respondBadRequest
import app.mcorg.presentation.utils.respondEmptyHtml
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

/**
 * MCO-507 — answering the folded tail of small questions in one action.
 *
 * Three endpoints, all under `/worlds/{worldId}/projects/{projectId}/plan/attention/bulk`:
 *
 *   GET     the control (the offer, the picks it would make, the button) — lazy-loaded into the
 *           "Needs attention" section so the preview and the write are computed by *one* piece of
 *           server code. A template that computed its own preview could disagree with what the
 *           POST then applies, and the whole action rests on it not doing that.
 *   POST    apply them, as ordinary tag-member overrides.
 *   DELETE  revert exactly the rows a POST created (`?ids=`).
 *
 * Authorization is the route's, not this file's: these sit inside the world-participant gate in
 * `WorldHandler` with the rest of the plan endpoints.
 */

/**
 * Below this many folded questions there is no offer.
 *
 * Zero is obvious. One is the interesting case and the answer is still no: the action would cost a
 * disclosure, a read and a click to replace a click, and it would put a decision behind a bulk
 * affordance when there is no bulk. The fold's own [foldedAttentionQuestions] rule already never
 * hides fewer than three, so this is a floor rather than a second policy.
 */
private const val MIN_BULK_QUESTIONS = 2

/**
 * The folded questions paired with the member the picker would recommend, in the order the section
 * shows them.
 *
 * Empty whenever anything is missing — no plan, no ingested graph, a tag with no rankable member.
 * A question with no recommendation is dropped rather than guessed at; it stays a question.
 */
private suspend fun bulkRecommendations(worldId: Int, projectId: Int): List<RecommendedAnswer> {
    val plan = deriveOrNull(projectId, worldId) ?: return emptyList()
    val (graph, costModel) = graphAndCostModel(worldId, projectId) ?: return emptyList()
    return recommendedAnswers(plan, graph, costModel)
}

/** [bulkRecommendations] for a plan already derived, ranked with the model that plan was ranked with. */
private fun recommendedAnswers(
    plan: GatheringPlan,
    graph: ItemSourceGraph,
    costModel: UnitCostModel,
): List<RecommendedAnswer> =
    foldedAttentionQuestions(plan.activityList).mapNotNull { activity ->
        val tag = activity.item as? MinecraftTag ?: return@mapNotNull null
        // The same model the picker ranks with, so this button's pick is the option the picker
        // marks "quickest ★". It no longer needs a demand to say that: the cost model has one
        // answer at every size (MCO-522), which also removes the risk that the button and the
        // picker found *different* demands for the same question and diverged on that alone.
        val member = TagMemberRanking.recommended(graph, tag.content, costModel = costModel)
            ?: return@mapNotNull null
        RecommendedAnswer(
            tagId = tag.id,
            tagName = tag.name,
            memberId = member.id,
            memberName = member.name,
        )
    }

/**
 * The bulk answer's picks, as [GenerateGatheringPlanStep.deriveAnswering] wants them: none below
 * [MIN_BULK_QUESTIONS], so a plan with too few folded questions is derived (and stored) once and
 * not answered at all.
 */
private val bulkAnswerer: TagAnswerer = { plan, graph, costModel ->
    recommendedAnswers(plan, graph, costModel)
        .takeIf { it.size >= MIN_BULK_QUESTIONS }
        .orEmpty()
        .associate { it.tagId to it.memberId }
}

/**
 * The rows the bulk answer wrote, and the demand generation to store its plan under; [storeUnder]
 * null: don't. [invalidated] says why: someone else changed the project's inputs after the
 * derivation read them, so its plan is not of the current inputs either.
 */
internal data class WrittenAnswers(val ids: List<Int>, val storeUnder: Long?, val invalidated: Boolean = false)

/**
 * Writes [answers] as tag-member overrides in one transaction, and hands the derivation that chose
 * them its store (MCO-823).
 *
 * The answers were chosen from a plan derived before they existed, and each write bumps the
 * project's demand generation (V2_73_0's trigger), so that derivation's own generation can no
 * longer be stored under. What can: the generation after the writes, when the writes' own bumps
 * account for all of the difference from [readGeneration]. Anything more is someone else's
 * invalidation, and the plan is not stored (MCO-584).
 *
 * The bumps are counted rather than fenced with a lock on the state row taken first: every other
 * writer locks an override row and then, through the trigger, the state row, and taking them the
 * other way round deadlocks against a single answer or an undo on the same tag. Once the first
 * write's trigger has run, this transaction holds the state row until it commits, so nothing can
 * bump it between that and the read below; a bump before it shows up as a difference.
 *
 * `plannerPick` is set to the same member that is being written — by construction these rows agree
 * with the recommendation, which is what makes them readable later as "took the offer" rather than
 * as corrections (MCO-506).
 */
internal suspend fun writeAnswers(
    projectId: Int,
    answers: Map<String, String>,
    readGeneration: Long?,
): Result<AppFailure.DatabaseError, WrittenAnswers> =
    DatabaseSteps.transaction<Map<String, String>, WrittenAnswers> { tx ->
        object : Step<Map<String, String>, AppFailure.DatabaseError, WrittenAnswers> {
            override suspend fun process(input: Map<String, String>): Result<AppFailure.DatabaseError, WrittenAnswers> {
                val upsert = UpsertPlanOverrideStep(projectId)
                val written = input.map { (tagId, memberId) ->
                    val choice = PlanOverride.TagMember(itemId = tagId, memberItemId = memberId, plannerPick = memberId)
                    when (val r = upsert.upsertIn(tx, choice)) {
                        is Result.Success -> r.value
                        is Result.Failure -> return r
                    }
                }
                // Only the rows this wrote: one it merely touched already said the same, and is the
                // user's own answer, which the undo must leave alone.
                val ids = written.filter { it.inserted }.map { it.id }
                if (readGeneration == null) return Result.success(WrittenAnswers(ids, storeUnder = null))
                val after = when (val r = ReadDemandGenerationStep(projectId, tx).process(Unit)) {
                    is Result.Success -> r.value
                    is Result.Failure -> return r
                }
                val ours = after - written.sumOf { it.bumps } == readGeneration
                return Result.success(WrittenAnswers(ids, storeUnder = after.takeIf { ours }, invalidated = !ours))
            }
        }
    }.process(answers)

/**
 * GET /worlds/{worldId}/projects/{projectId}/plan/attention/bulk
 *
 * The control fragment, or an empty body when there is nothing to offer — the section's slot then
 * simply stays empty rather than rendering an affordance with no picks behind it.
 */
suspend fun ApplicationCall.handleGetBulkAnswerControl() {
    val worldId = getWorldId()
    val projectId = getProjectId()

    val picks = bulkRecommendations(worldId, projectId)
    if (picks.size < MIN_BULK_QUESTIONS) {
        respondEmptyHtml()
        return
    }
    respondHtml(bulkAnswerControl(worldId, projectId, picks))
}

/**
 * POST /worlds/{worldId}/projects/{projectId}/plan/attention/bulk
 *
 * Applies the recommendation for every folded question as an ordinary tag-member override, and
 * re-renders the List lens with an undo toast swapped in out-of-band.
 *
 * The questions are recomputed here rather than taken from the request: a page that has been open
 * a while may be describing a fold that no longer exists, and an action that answered a *lead*
 * question because the client said so would be exactly the failure this design avoids.
 *
 * `plannerPick` is set to the same member that is being written — by construction these rows agree
 * with the recommendation, which is what makes them readable later as "took the offer" rather than
 * as corrections (MCO-506).
 */
suspend fun ApplicationCall.handleBulkAnswerFoldedQuestions() {
    val worldId = getWorldId()
    val projectId = getProjectId()

    // One derivation (MCO-823): its first engine run finds the folded questions and their picks,
    // its second draws the plan with them answered. Not stored until the answers are.
    val derived = when (val r = GenerateGatheringPlanStep.deriveAnswering(GatheringPlanInput(projectId, worldId), bulkAnswerer)) {
        is Result.Success -> r.value
        is Result.Failure -> {
            defaultHandleError(r.error)
            return
        }
    }
    if (derived.answers.isEmpty()) {
        respondBadRequest("There are no folded questions left to answer.")
        return
    }

    val written = when (val r = writeAnswers(projectId, derived.answers, derived.readGeneration)) {
        is Result.Success -> r.value
        is Result.Failure -> {
            defaultHandleError(r.error)
            return
        }
    }
    written.storeUnder?.let { GenerateGatheringPlanStep.storeAfterAnswers(derived, it) }

    // Someone else changed the project's inputs after the derivation read them: its plan has the
    // answers but not their change, so the plan drawn is derived again from what is stored now.
    val plan = derived.plan.takeUnless { written.invalidated }
    val fragment = listRerenderFragment(worldId, projectId, derived = plan) ?: return
    respondHtml(fragment + bulkAnswerUndoToast(worldId, projectId, written.ids))
}

/**
 * DELETE /worlds/{worldId}/projects/{projectId}/plan/attention/bulk?ids=1,2,3
 *
 * Reverts exactly the rows the POST created. By row id, because "revert those N" has to leave
 * alone anything the user answered themselves, and only identity can promise that — the delete is
 * additionally scoped to this project and to live rows in [DeletePlanOverridesByIdStep].
 */
suspend fun ApplicationCall.handleUndoBulkAnswer() {
    val worldId = getWorldId()
    val projectId = getProjectId()

    val ids = request.queryParameters["ids"].orEmpty()
        .split(',')
        .mapNotNull { it.trim().toIntOrNull() }

    if (ids.isEmpty()) {
        respondBadRequest()
        return
    }

    when (val r = DeletePlanOverridesByIdStep(projectId).process(ids)) {
        is Result.Failure -> {
            defaultHandleError(r.error)
            return
        }
        is Result.Success -> { /* continue */ }
    }

    val fragment = listRerenderFragment(worldId, projectId) ?: return
    respondHtml(fragment + bulkAnswerToastDismissal())
}
