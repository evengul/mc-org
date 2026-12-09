package app.mcorg.pipeline.idea.single

import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.creditsFirst
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.model.idea.Author
import kotlinx.serialization.json.Json
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.handler.respondInPlace
import app.mcorg.presentation.templated.idea.DESIGN_SHARING_ID
import app.mcorg.presentation.templated.idea.designSharingFragment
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

    val needs = when (val result = GetIdeaSharingNeedsStep.process(ideaId)) {
        is Result.Failure -> { defaultHandleError(result.error); return }
        is Result.Success -> result.value
    }
    if (needs.isNotEmpty()) {
        handlePipeline(onSuccess = { state: SharingState ->
            respondInPlace(designSharingFragment(state, user), target = "#$DESIGN_SHARING_ID")
        }) {
            loadSharingState(ideaId)
        }
        return
    }

    handlePipeline(onSuccess = { state: SharingState -> respondHtml(designSharingFragment(state, user)) }) {
        PublishIdeaToHubStep.run(ideaId)
        loadSharingState(ideaId)
    }
}

/**
 * PATCH /designs/{ideaId}/private — take a shared design off the hub (MCO-640).
 *
 * The route carries IdeaEditorPlugin only: no publishing role is needed to take your own design
 * back. It is also how the author of a shared design saves it without something sharing needs.
 * Its world shares (MCO-774) are untouched: they were never lifted by going public, and they
 * reach their worlds again now.
 */
suspend fun ApplicationCall.handleMakeIdeaPrivate() {
    val ideaId = getIdeaId()
    val user = getUser()

    handlePipeline(onSuccess = { state: SharingState -> respondHtml(designSharingFragment(state, user)) }) {
        MakeIdeaPrivateStep.run(ideaId)
        loadSharingState(ideaId)
    }
}

/**
 * Never from PENDING_REVIEW (MCO-311): a waiting design leaves the queue only through a decision,
 * which closes its review row. These two would leave the row open.
 */
internal val PublishIdeaToHubStep = DatabaseSteps.update<Int>(
    sql = SafeSQL.update("UPDATE ideas SET visibility = 'PUBLIC', updated_at = NOW() WHERE id = ? AND visibility <> 'PENDING_REVIEW'"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) }
)

internal val MakeIdeaPrivateStep = DatabaseSteps.update<Int>(
    sql = SafeSQL.update("UPDATE ideas SET visibility = 'PRIVATE', updated_at = NOW() WHERE id = ? AND visibility <> 'PENDING_REVIEW'"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) }
)

private val sharingNeedsJson = Json { ignoreUnknownKeys = true }

/**
 * What a stored design still needs before it can be shared. Materials count from either list: the
 * base one, or a build-time variant's own (MCO-463) — both are rows of `idea_item_requirements`.
 * [DesignPageData.sharingNeeds] and the form's save answer the same question from what they hold.
 */
val GetIdeaSharingNeedsStep = DatabaseSteps.query<Int, List<SharingNeed>>(
    sql = SafeSQL.select(
        """
        SELECT
            EXISTS(SELECT 1 FROM idea_item_requirements r WHERE r.idea_id = i.id) AS has_materials,
            i.minecraft_version_range::text AS minecraft_version_range,
            i.author IS NOT NULL AS has_author,
            i.author::text AS author,
            i.source_url IS NOT NULL AS has_source,
            (SELECT mp.username FROM minecraft_profiles mp WHERE mp.user_id = i.created_by LIMIT 1) AS creator_name,
            -- firstItemUsedFasterThanMade, in SQL: one mode, one item, both rates measured (a
            -- comparison with NULL is never true).
            EXISTS(
                SELECT 1
                FROM idea_production_uses u
                JOIN idea_production_rates r ON r.mode_id = u.mode_id AND r.item_id = u.item_id
                JOIN idea_production_modes m ON m.id = u.mode_id
                WHERE m.idea_id = i.id AND u.rate_per_hour > r.rate_per_hour
            ) AS uses_more_than_it_makes,
            -- isUnnamedWayName, in SQL: more than one way, and one still carries the stand-in name
            -- an unnamed way is saved as (MCO-804).
            (SELECT COUNT(*) FROM idea_production_modes m WHERE m.idea_id = i.id) > 1
                AND EXISTS(
                    SELECT 1 FROM idea_production_modes m
                    WHERE m.idea_id = i.id AND m.name ~ '^Way [1-9][0-9]*$'
                ) AS unnamed_ways
        FROM ideas i
        WHERE i.id = ?
        """.trimIndent()
    ),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = { rs ->
        rs.next()
        sharingNeeds(
            hasMaterials = rs.getBoolean("has_materials"),
            // Decoded, not tested for NULL: overlapping ranges and a missing note are needs too (MCO-454).
            versions = rs.getString("minecraft_version_range")?.let { DesignVersionsJson.decode(it) },
            hasCredit = rs.getBoolean("has_author"),
            hasSource = rs.getBoolean("has_source"),
            creditedToCreator = rs.getString("author")
                ?.let { sharingNeedsJson.decodeFromString(Author.serializer(), it) }
                .creditsFirst(rs.getString("creator_name")),
            usesMoreThanItMakes = rs.getBoolean("uses_more_than_it_makes"),
            unnamedWays = rs.getBoolean("unnamed_ways"),
        )
    }
)
