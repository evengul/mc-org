package app.mcorg.pipeline.idea.single

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.handler.respondInPlace
import app.mcorg.presentation.templated.idea.IDEA_VISIBILITY_ID
import app.mcorg.presentation.templated.idea.ideaVisibilityControlFragment
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall

/**
 * PATCH /designs/{ideaId}/public — move a private design onto the community hub (MCO-291).
 *
 * The route carries IdeaEditorPlugin (the caller may change this design) and
 * [app.mcorg.presentation.plugins.IdeaPublisherPlugin] (they hold the publishing role).
 *
 * The design must have everything sharing needs (MCO-640). The Share button is only drawn when it
 * does, so a refusal here is a design that changed in another tab: the control is re-rendered in
 * place, saying what it now needs.
 */
suspend fun ApplicationCall.handlePublishIdeaToHub() {
    val ideaId = getIdeaId()
    val user = getUser()

    val idea = when (val result = GetIdeaStep.process(ideaId)) {
        is Result.Failure -> { defaultHandleError(result.error); return }
        is Result.Success -> result.value
    }
    val needs = when (val result = GetIdeaSharingNeedsStep.process(ideaId)) {
        is Result.Failure -> { defaultHandleError(result.error); return }
        is Result.Success -> result.value
    }
    if (needs.isNotEmpty()) {
        respondInPlace(ideaVisibilityControlFragment(idea, user, needs), target = "#$IDEA_VISIBILITY_ID")
        return
    }

    handlePipeline(
        onSuccess = {
            respondHtml(ideaVisibilityControlFragment(idea.copy(visibility = IdeaVisibility.PUBLIC), user, emptyList()))
        }
    ) {
        PublishIdeaToHubStep.run(ideaId)
    }
}

/**
 * PATCH /designs/{ideaId}/private — take a shared design off the hub (MCO-640).
 *
 * The route carries IdeaEditorPlugin only: no publishing role is needed to take your own design
 * back. It is also how the author of a shared design saves it without something sharing needs.
 */
suspend fun ApplicationCall.handleMakeIdeaPrivate() {
    val ideaId = getIdeaId()
    val user = getUser()

    handlePipeline(
        onSuccess = { (idea, needs) ->
            respondHtml(ideaVisibilityControlFragment(idea, user, needs))
        }
    ) {
        MakeIdeaPrivateStep.run(ideaId)
        GetIdeaStep.run(ideaId) to GetIdeaSharingNeedsStep.run(ideaId)
    }
}

internal val PublishIdeaToHubStep = DatabaseSteps.update<Int>(
    sql = SafeSQL.update("UPDATE ideas SET visibility = 'PUBLIC', updated_at = NOW() WHERE id = ?"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) }
)

internal val MakeIdeaPrivateStep = DatabaseSteps.update<Int>(
    sql = SafeSQL.update("UPDATE ideas SET visibility = 'PRIVATE', updated_at = NOW() WHERE id = ?"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) }
)

/**
 * What a stored design still needs before it can be shared. Materials count from either list: the
 * base one, or a build-time variant's own (MCO-463) — both are rows of `idea_item_requirements`.
 */
val GetIdeaSharingNeedsStep = DatabaseSteps.query<Int, List<SharingNeed>>(
    sql = SafeSQL.select(
        """
        SELECT
            EXISTS(SELECT 1 FROM idea_item_requirements r WHERE r.idea_id = i.id) AS has_materials,
            i.minecraft_version_range IS NOT NULL AS has_version_range,
            i.author IS NOT NULL AS has_author
        FROM ideas i
        WHERE i.id = ?
        """.trimIndent()
    ),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = { rs ->
        rs.next()
        sharingNeeds(
            hasMaterials = rs.getBoolean("has_materials"),
            hasVersionRange = rs.getBoolean("has_version_range"),
            hasCredit = rs.getBoolean("has_author"),
        )
    }
)
