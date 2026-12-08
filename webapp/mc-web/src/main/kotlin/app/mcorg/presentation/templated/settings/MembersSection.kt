package app.mcorg.presentation.templated.settings

import app.mcorg.domain.model.invite.Invite
import app.mcorg.domain.model.invite.InviteStatus
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.domain.model.user.WorldMember
import app.mcorg.presentation.*
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.personRow
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.settingsSection
import app.mcorg.presentation.templated.utils.formatAsDate
import app.mcorg.presentation.templated.utils.formatAsExpiry
import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.templated.utils.toPrettyEnumName
import kotlinx.html.*
import kotlinx.html.stream.createHTML

val validInitialRoles = listOf(
    Role.MEMBER,
    Role.ADMIN
)

const val MEMBER_LIST_ID = "member-list"
const val INVITATION_HISTORY_ID = "invitation-history"
const val INVITATION_HISTORY_CONTROL_ID = "invitation-history-control"

/**
 * Members and invitations as one section (MCO-731): the member rows first, a pending invitation as
 * a row among them, then the form that invites a player. Names alone, no avatar: a player's head is
 * its own issue.
 *
 * Past invitations are a count by the Send button, and the history opens from it. The Pending and
 * History pills are gone: pending is what the rows show, and nothing else needs filtering.
 */
fun DIV.membersSection(data: SettingsPageData) {
    settingsSection(
        id = "members",
        title = "Members",
        subtitle = "Admins can change these settings. Only the owner can delete the world.",
    ) {
        div("section__card") {
            membersList(data.currentUser, data.members, data.invitations.filter { it.status is InviteStatus.Pending })
            invitePlayer(data.world.id, data.invitationCounts.all - data.invitationCounts.pending)
        }
    }
}

private fun DIV.membersList(currentUser: TokenProfile, members: List<WorldMember>, pending: List<Invite>) {
    val currentMember = members.find { it.id == currentUser.id }
    ul("person-row-list") {
        id = MEMBER_LIST_ID
        members.forEach { member ->
            personRow(rowId = "member-${member.id}") {
                start {
                    div("person-row__info") {
                        p("person-row__name person-row__name--mono") { +member.displayName }
                        p("person-row__meta subtle") {
                            if (member.id == currentUser.id) {
                                +"You · joined ${member.createdAt.formatAsDate()}"
                            } else {
                                +"Joined ${member.createdAt.formatAsDate()}"
                            }
                        }
                    }
                }
                end {
                    val editable = member.worldRole != Role.OWNER &&
                        currentMember != null && currentMember.worldRole.isHigherThan(member.worldRole)
                    if (editable) {
                        roleForm(member)
                        dangerButton(small = true) {
                            type = ButtonType.button
                            hxDeleteWithConfirm(
                                url = "${Link.Worlds.world(member.worldId).to}/settings/members/${member.id}",
                                title = "Remove member",
                                confirmLabel = "Remove",
                                description = "${member.displayName} loses access to this world and its projects. You can invite them again."
                            )
                            hxTarget("#member-${member.id}")
                            hxSwap("delete")
                            +"Remove"
                        }
                    } else {
                        span("person-row__role") { +member.worldRole.toPrettyEnumName() }
                    }
                }
            }
        }
        pending.sortedBy { it.createdAt }.forEach { pendingInviteRow(it) }
    }
}

/**
 * The role select. It is its own form so a refusal lands in this row's slot and not in another
 * member's, and it answers in words beside the select: "Saved" on success, the reason on a refusal.
 */
private fun FlowContent.roleForm(member: WorldMember) {
    form(classes = "member-role-form") {
        hxPatch("${Link.Worlds.world(member.worldId).to}/settings/members/${member.id}/role")
        hxTarget("#member-${member.id}-role-status")
        hxSwap("innerHTML")
        hxTrigger("change")
        select(classes = "form-control") {
            name = "role"
            attributes["aria-label"] = "Role of ${member.displayName}"
            Role.entries.filter { it != Role.BANNED && it != Role.OWNER }.forEach { role ->
                option {
                    value = role.name
                    selected = role == member.worldRole
                    +role.toPrettyEnumName()
                }
            }
        }
        span("member-role-form__status") {
            id = "member-${member.id}-role-status"
            attributes["role"] = "status"
        }
        fieldError("role")
    }
}

/** A pending invitation, as a row among the members: who, then what it offers and when it runs out. */
fun UL.pendingInviteRow(invite: Invite) {
    personRow(rowId = "invite-${invite.id}") {
        start {
            div("person-row__info") {
                p("person-row__name person-row__name--mono") { +invite.toUsername }
                p("person-row__meta subtle") {
                    +(
                        "${invite.role.toPrettyEnumName()} · invited ${invite.createdAt.formatAsRelative()} · " +
                            "runs out ${invite.expiresAt.formatAsExpiry()}"
                        )
                }
            }
        }
        end { inviteRowEnd(invite) }
    }
}

/** The row alone, for the response to sending an invitation. */
fun pendingInviteRowFragment(invite: Invite): String =
    createHTML(prettyPrint = false).ul { pendingInviteRow(invite) }
        .removePrefix("<ul>").removeSuffix("</ul>")

private fun DIV.invitePlayer(worldId: Int, pastCount: Int) {
    div("invite-player") {
        sectionHeading("Invite a player", level = 3, classes = "invite-player__label")
        form(classes = "invite-player__form") {
            encType = FormEncType.applicationXWwwFormUrlEncoded
            hxTarget("#$MEMBER_LIST_ID")
            hxSwap("beforeend")
            hxPost("${Link.Worlds.world(worldId).to}/settings/members/invitations")
            hxOnSuccess(OnSuccess.Reset)
            div("invite-player__inputs") {
                div("input-group") {
                    label {
                        htmlFor = "invite-username-input"
                        +"Minecraft username"
                        span("required-indicator") { +"*" }
                    }
                    input(type = InputType.text, name = "toUsername", classes = "form-control") {
                        id = "invite-username-input"
                        placeholder = "Alex"
                        required = true
                    }
                }
                div("input-group") {
                    label {
                        htmlFor = "invite-role-input"
                        +"Role"
                        span("required-indicator") { +"*" }
                    }
                    select(classes = "form-control") {
                        id = "invite-role-input"
                        name = "role"
                        validInitialRoles.forEach {
                            option {
                                value = it.name
                                selected = it == Role.MEMBER
                                +it.toPrettyEnumName()
                            }
                        }
                    }
                }
            }
            fieldError("toUsername")
            fieldError("role")
            div("invite-player__actions") {
                primaryButton {
                    type = ButtonType.submit
                    +"Send invitation"
                }
                invitationHistoryControl(worldId, pastCount)
            }
        }
        div { id = INVITATION_HISTORY_ID }
    }
}

/**
 * "3 past invitations", which opens the history under the form; "No past invitations" when there
 * are none. Redrawn out of band when cancelling an invitation moves one into the past.
 */
fun FlowContent.invitationHistoryControl(worldId: Int, pastCount: Int, oob: Boolean = false) {
    div("invite-player__history") {
        id = INVITATION_HISTORY_CONTROL_ID
        if (oob) hxOutOfBands("true")
        if (pastCount == 0) {
            span("subtle") { +"No past invitations" }
        } else {
            ghostButton(small = true) {
                type = ButtonType.button
                hxGet("${Link.Worlds.world(worldId).settings().to}?status=history")
                hxTarget("#$INVITATION_HISTORY_ID")
                hxSwap("innerHTML")
                +(if (pastCount == 1) "1 past invitation" else "$pastCount past invitations")
            }
        }
    }
}

/** The out-of-band redraw of the history control, as the response to a cancelled invitation. */
fun invitationHistoryControlOob(worldId: Int, pastCount: Int): String =
    createHTML(prettyPrint = false).div { invitationHistoryControl(worldId, pastCount, oob = true) }
        .removePrefix("<div>").removeSuffix("</div>")

/** The history: invitations that are no longer pending, newest first, with how each ended. */
fun UL.worldInvitations(invitations: List<Invite>) {
    id = "invitation-history-list"
    classes = classes + "person-row-list"
    if (invitations.isEmpty()) {
        personRow(rowId = "empty-invitations-list", empty = true) {
            start { p("subtle") { +"No past invitations." } }
        }
        return
    }
    invitations.sortedByDescending { it.createdAt }.forEach { invite ->
        personRow(rowId = "invite-${invite.id}") {
            start {
                div("person-row__info") {
                    p("person-row__name person-row__name--mono") { +invite.toUsername }
                    p("person-row__meta subtle") {
                        +(
                            "${invite.role.toPrettyEnumName()} · ${invite.status::class.simpleName} · " +
                                "invited ${invite.createdAt.formatAsRelative()}"
                            )
                    }
                }
            }
        }
    }
}

fun FlowContent.inviteRowEnd(invite: Invite) {
    ghostButton(small = true) {
        type = ButtonType.button
        hxDeleteWithConfirm(
            url = Link.Worlds.world(invite.worldId).settings().to + "/members/invitations/${invite.id}",
            title = "Cancel invitation",
            confirmLabel = "Cancel invitation",
            cancelLabel = "Keep invitation",
            description = "The invitation stops working. You can send a new one later."
        )
        hxTarget("#invite-${invite.id}")
        hxSwap("delete")
        +"Cancel invitation"
    }
}
