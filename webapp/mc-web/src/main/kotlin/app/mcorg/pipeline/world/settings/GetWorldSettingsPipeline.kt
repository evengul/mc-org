package app.mcorg.pipeline.world.settings

import app.mcorg.api.ListReporterTokensStep
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.WorldMember
import app.mcorg.pipeline.Result
import app.mcorg.presentation.handler.defaultHandleError
import app.mcorg.pipeline.pipelineResult
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.minecraftfiles.GetSupportedVersionsStep
import app.mcorg.pipeline.world.ValidateWorldMemberRole
import app.mcorg.pipeline.world.commonsteps.GetWorldStep
import app.mcorg.pipeline.world.extractors.toWorldMembers
import app.mcorg.pipeline.world.invitations.CountWorldInvitationsStep
import app.mcorg.pipeline.world.invitations.GetWorldInvitationsStep
import app.mcorg.pipeline.world.invitations.InvitationStatusFilter
import app.mcorg.config.AppConfig
import app.mcorg.pipeline.world.settings.general.worldVersionImpact
import app.mcorg.pipeline.world.settings.invitations.handleGetInvitationListFragment
import app.mcorg.presentation.templated.settings.SettingsPageData
import app.mcorg.presentation.templated.settings.discordConnections
import app.mcorg.presentation.templated.settings.worldSettingsPage
import app.mcorg.webhook.WebhookStore
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*

suspend fun ApplicationCall.handleGetWorldSettings() {
    val user = this.getUser()
    val worldId = this.getWorldId()

    val isHtmxRequest = request.headers["HX-Request"] == "true"
    val rawStatus = request.queryParameters["status"]
    val status = InvitationStatusFilter.fromApiName(rawStatus, default = null)

    // HTMX request asking for the invitation list fragment only
    if (isHtmxRequest && status != null) {
        handleGetInvitationListFragment()
        return
    }

    // The page lists pending invitations as rows among the members; the history is fetched on demand.
    val statusFilter = InvitationStatusFilter.PENDING

    val dataResult = handleGetSettingsPageData(worldId, statusFilter)
    if (dataResult is Result.Failure) {
        // The status page with its reference: a bare status renders as a blank page.
        defaultHandleError(dataResult.error)
        return
    }

    val data = (dataResult as Result.Success).value

    respondHtml(worldSettingsPage(user, data))
}

suspend fun ApplicationCall.handleGetSettingsPageData(
    worldId: Int,
    statusFilter: InvitationStatusFilter,
): Result<AppFailure.DatabaseError, SettingsPageData> {
    val user = this.getUser()
    val supportedVersions = GetSupportedVersionsStep.getSupportedVersions()
    val isOwner = ValidateWorldMemberRole<Unit>(user, Role.OWNER, worldId).process(Unit) is Result.Success
    val currentUserRole = if (isOwner) Role.OWNER else Role.ADMIN

    val discordConfigured = !AppConfig.seamDiscordUrl.isNullOrBlank() && !AppConfig.webhookSharedSecret.isNullOrBlank()
    val subscriptions = WebhookStore.findActiveSubscriptions(worldId)
    val connections = discordConnections(subscriptions, AppConfig.seamDiscordUrl)

    // Empty is a real, renderable state — the loud "no server connected" case — so a failure here
    // must not cost the whole settings page. It must not be *mistaken* for that state either, so a
    // failure stays distinguishable as null rather than collapsing to an empty list.
    val reporterTokens = (ListReporterTokensStep.process(worldId) as? Result.Success)?.value

    return pipelineResult {
        val (world, invitations, counts, members) = parallel(
            { GetWorldStep.run(worldId) },
            { GetWorldInvitationsStep(worldId).run(statusFilter) },
            { CountWorldInvitationsStep(worldId).run(Unit) },
            { getWorldMembersStep.run(worldId) },
        )
        val projectCount = CountWorldProjectsStep.run(worldId)
        SettingsPageData(
            world = world,
            supportedVersions = supportedVersions,
            currentUser = user,
            currentUserRole = currentUserRole,
            members = members,
            projectCount = projectCount,
            invitations = invitations,
            invitationCounts = counts,
            statusFilter = statusFilter,
            discordConfigured = discordConfigured,
            discordConnections = connections,
            reporterTokens = reporterTokens,
            // Against the version the world is already on, so the General tab can say what is
            // stranded right now rather than only what a pending switch would strand (MCO-157).
            currentVersionImpact = worldVersionImpact(worldId, world.version.toString()).getOrNull(),
        )
    }
}

/** Every project, shelved ones too: they all go when the world does (MCO-730). */
private val CountWorldProjectsStep = DatabaseSteps.query<Int, Int>(
    SafeSQL.select("SELECT COUNT(id) FROM projects WHERE world_id = ?"),
    parameterSetter = { statement, worldId -> statement.setInt(1, worldId) },
    resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 },
)

private val getWorldMembersStep = DatabaseSteps.query<Int, List<WorldMember>>(
    SafeSQL.select("""
        SELECT
            id,
            user_id,
            world_id,
            display_name,
            world_role,
            updated_at,
            created_at
        FROM
            world_members
            WHERE world_id = ?;
    """.trimIndent()),
    parameterSetter = { statement, input ->
        statement.setInt(1, input)
    },
    resultMapper = { it.toWorldMembers() }
)
