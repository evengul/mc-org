package app.mcorg.presentation.templated.profile

import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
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

fun profilePage(user: TokenProfile): String = pageShell(
    pageTitle = "Seam — Profile",
    user = user,
) {
    appHeader(
        user = user,
        breadcrumbBlock = {
            current("Profile")
        }
    )
    main {
        container {
            pageHeading(title = "${user.minecraftUsername}'s Profile")
            div("profile-page__sections") {
                accountSection()
                if (user.isSuperAdmin) adminSection()
                deleteAccountSection(user.minecraftUsername)
            }
        }
    }
}

private fun kotlinx.html.FlowContent.accountSection() {
    section(
        title = "Account",
        subtitle = "Sign out of your account on this device. You will need to sign in again to access your worlds and projects.",
        tight = true,
    ) {
        linkButton(ButtonVariant.SECONDARY) {
            href = "/auth/sign-out"
            +"Sign out"
        }
    }
}

/** Superadmins only: `/admin` answers 404 to everyone else, so nobody else is shown the way in. */
private fun kotlinx.html.FlowContent.adminSection() {
    section(title = "Admin", tight = true) {
        linkButton(ButtonVariant.SECONDARY, href = Link.AdminDashboard.to) { +"Users and worlds" }
    }
}

private fun kotlinx.html.FlowContent.deleteAccountSection(username: String) {
    dangerZone(
        description = "Permanently delete your account and all associated data. This action cannot be undone.",
    ) {
        dangerButton {
            type = ButtonType.button
            hxDeleteWithConfirm(
                url = "/account",
                title = "Delete account",
                confirmLabel = "Delete account",
                description = "Are you sure you want to delete your account? This action cannot be undone.",
                warning = "This permanently deletes your account, your designs and comments, and any world you are the only member of. Worlds with other members are kept for them.",
                confirmText = username
            )
            +"Delete account"
        }
    }
}
