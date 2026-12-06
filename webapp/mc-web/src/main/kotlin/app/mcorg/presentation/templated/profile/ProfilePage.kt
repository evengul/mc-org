package app.mcorg.presentation.templated.profile

import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.templated.dsl.personRow
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.AccountWorld
import app.mcorg.presentation.templated.dsl.accountDeletionSentence
import app.mcorg.presentation.templated.dsl.dangerZone
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.section
import kotlinx.html.ButtonType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.ul

/**
 * One world the player is a member of, as the profile lists it (MCO-734). [hasOtherMembers] is
 * judged as the account deletion judges it: another member who is not banned.
 */
data class ProfileWorld(
    val id: Int,
    val name: String,
    val projectCount: Int,
    val memberCount: Int,
    val role: Role,
    val hasOtherMembers: Boolean,
) {
    fun forDeletion() = AccountWorld(name, hasOtherMembers)
}

fun profilePage(user: TokenProfile, worlds: List<ProfileWorld> = emptyList()): String = pageShell(
    pageTitle = "Profile",
    user = user,
) {
    appHeader(
        user = user,
        pageName = user.minecraftUsername,
        breadcrumbBlock = {
            current("Profile")
        }
    )
    main {
        container {
            pageHeading(title = user.minecraftUsername, titleInHeader = true)
            div("profile-page__sections") {
                worldsSection(worlds)
                if (user.isSuperAdmin) adminSection()
                signOutSection()
                deleteAccountSection(user.minecraftUsername, worlds.map { it.forDeletion() })
            }
        }
    }
}

/**
 * The worlds deleting the account would touch, which the page used to leave out. Pending
 * invitations are not repeated here: they live on the Worlds page.
 */
private fun kotlinx.html.FlowContent.worldsSection(worlds: List<ProfileWorld>) {
    section(title = "Your worlds", id = "worlds", tight = true) {
        if (worlds.isEmpty()) {
            p("profile-page__empty") {
                +"You are not in any world yet. "
                a(href = Link.Worlds.to) { +"Go to Worlds" }
            }
        } else {
            ul("person-row-list") {
                worlds.forEach { world ->
                    personRow(rowId = "profile-world-${world.id}") {
                        start {
                            a(href = Link.Worlds.world(world.id).roadmap().to, classes = "person-row__name") { +world.name }
                            span("person-row__meta") {
                                +"${plural(world.projectCount, "project")} · ${plural(world.memberCount, "member")}"
                            }
                        }
                        end { span("person-row__role") { +world.role.name.lowercase().replaceFirstChar { it.uppercase() } } }
                    }
                }
            }
        }
    }
}

private fun plural(count: Int, noun: String) = if (count == 1) "1 $noun" else "$count ${noun}s"

private fun kotlinx.html.FlowContent.signOutSection() {
    section(title = "Sign out", tight = true) {
        linkButton(ButtonVariant.SECONDARY) {
            href = "/auth/sign-out"
            +"Sign out on this device"
        }
    }
}

/** Superadmins only: `/admin` answers 404 to everyone else, so nobody else is shown the way in. */
private fun kotlinx.html.FlowContent.adminSection() {
    section(title = "Admin", tight = true) {
        linkButton(ButtonVariant.SECONDARY, href = Link.AdminDashboard.to) { +"Users and worlds" }
    }
}

private fun kotlinx.html.FlowContent.deleteAccountSection(username: String, worlds: List<AccountWorld>) {
    dangerZone(
        title = "Delete account",
        sentence = accountDeletionSentence(worlds),
    ) {
        dangerButton {
            type = ButtonType.button
            hxDeleteWithConfirm(
                url = "/account",
                title = "Delete account",
                confirmLabel = "Delete account",
                warning = "This permanently deletes your account, your designs and comments, and any world you are the only member of. Worlds with other members are kept for them.",
                confirmText = username
            )
            +"Delete account"
        }
    }
}
