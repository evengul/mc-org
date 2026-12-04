package app.mcorg.presentation.templated.dsl.components

import app.mcorg.presentation.templated.utils.toPrettyEnumName
import app.mcorg.presentation.templated.utils.formatAsExpiry
import app.mcorg.presentation.hxConfirm
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.invite.Invite
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.span
import java.time.ZonedDateTime

fun FlowContent.pendingInvitationsSection(invitations: List<Invite>) {
    if (invitations.isEmpty()) return
    section {
        id = "pending-invitations-section"
        classes = setOf("pending-invitations")
        div("pending-invitations__header") {
            h2("pending-invitations__heading") { +"Pending invitations" }
        }
        div("pending-invitations__list") {
            invitations.forEach { invitationRow(it) }
        }
    }
}

/**
 * Accept and Decline answer with the whole of `#worlds-content` (`invitationAnsweredHtml`), so a
 * joined world lands in the list and the section goes with its last row.
 */
fun FlowContent.invitationRow(invitation: Invite) {
    val role = invitation.role.toPrettyEnumName().lowercase()
    val rowId = "pending-invitation-${invitation.id}"
    div {
        id = rowId
        classes = setOf("invitation-row")
        div("invitation-row__content") {
            p("invitation-row__name") { +invitation.worldName }
            p("invitation-row__meta") {
                +"${invitation.fromUsername} invited you as ${article(role)} $role · runs out ${invitation.expiresAt.formatAsExpiry()}"
            }
        }
        div("invitation-row__actions") {
            ghostButton {
                type = ButtonType.button
                attributes["hx-patch"] = "/invites/${invitation.id}/decline"
                attributes["hx-target"] = "#worlds-content"
                attributes["hx-swap"] = "outerHTML"
                hxConfirm(
                    title = "Decline invitation",
                    confirmLabel = "Decline",
                    description = "You won't join ${invitation.worldName}. To join later, ${invitation.fromUsername} has to invite you again.",
                )
                +"Decline"
            }
            primaryButton {
                type = ButtonType.button
                attributes["hx-patch"] = "/invites/${invitation.id}/accept"
                attributes["hx-target"] = "#worlds-content"
                attributes["hx-swap"] = "outerHTML"
                +"Accept"
            }
        }
    }
}


private fun article(word: String) = if (word.firstOrNull()?.let { it in "aeiou" } == true) "an" else "a"
