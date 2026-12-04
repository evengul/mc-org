package app.mcorg.presentation.templated.settings

import app.mcorg.api.ReporterTokenRow
import app.mcorg.domain.model.invite.Invite
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.domain.model.user.WorldMember
import app.mcorg.domain.model.world.World
import app.mcorg.pipeline.world.invitations.CountWorldInvitationsResult
import app.mcorg.pipeline.world.settings.general.WorldVersionImpact
import app.mcorg.pipeline.world.invitations.InvitationStatusFilter
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.SettingsIndexItem
import app.mcorg.presentation.templated.dsl.WorldTab
import app.mcorg.presentation.templated.dsl.settingsLayout
import app.mcorg.presentation.templated.dsl.worldBar
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.main

data class SettingsPageData(
    val world: World,
    val supportedVersions: List<MinecraftVersion.Release>,
    val currentUser: TokenProfile,
    val currentUserRole: Role,
    val members: List<WorldMember>,
    /** Every project in the world, shelved ones included: all of them go with a delete (MCO-730). */
    val projectCount: Int = 0,
    val invitations: List<Invite>,
    val invitationCounts: CountWorldInvitationsResult,
    val statusFilter: InvitationStatusFilter,
    val discordConfigured: Boolean,
    val discordConnections: List<DiscordConnection>,
    /**
     * Live reporter tokens for this world (MCO-531). Empty is the loud "no server connected" case;
     * **null means the lookup failed**, which is a different thing and must not be rendered as
     * "no server connected" — that would tell an admin an actionable falsehood and send them off to
     * mint a second credential.
     */
    val reporterTokens: List<ReporterTokenRow>?,
    /**
     * Stored item ids the world's *current* version has no catalog entry for (MCO-157). Null when
     * the lookup failed — the settings page is worth rendering without the notice.
     */
    val currentVersionImpact: WorldVersionImpact? = null,
)

fun worldSettingsPage(user: TokenProfile, data: SettingsPageData): String = pageShell(
    pageTitle = "${data.world.name} settings",
    user = user,
) {
    appHeader(
        worldName = data.world.name,
        worldId = data.world.id,
        user = user,
        isWorldAdmin = true,
        // The breadcrumb locates the world; that this is its Settings is the tab's to say, as on
        // Roadmap and Projects (docs-ia, "Breadcrumb by page").
        breadcrumbBlock = {
            link("Worlds", "/worlds").current(data.world.name)
        }
    )
    main {
        container {
            worldBar(data.world.id, WorldTab.SETTINGS, isWorldAdmin = true)
            pageHeading(
                title = "World settings",
            )
            val isOwner = data.currentUserRole == Role.OWNER
            val index = buildList {
                add(SettingsIndexItem("general", "General"))
                add(SettingsIndexItem("members", "Members"))
                add(SettingsIndexItem("discord", "Discord"))
                add(SettingsIndexItem("server", "Connected server"))
                if (isOwner) add(SettingsIndexItem("delete", "Delete world"))
            }
            settingsLayout(index, contentId = "world-settings-content") {
                generalSection(data)
                membersSection(data)
                discordSection(data)
                reporterSection(data)
                if (isOwner) {
                    dangerSection(
                        data.world,
                        projectCount = data.projectCount,
                        memberCount = data.members.count { it.worldRole != Role.BANNED },
                    )
                }
            }
        }
    }
}
