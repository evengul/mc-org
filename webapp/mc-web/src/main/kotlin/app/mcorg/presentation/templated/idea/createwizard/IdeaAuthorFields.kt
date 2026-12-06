package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.idea.Author
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.fieldError
import kotlinx.html.BUTTON
import kotlinx.html.ButtonType
import kotlinx.html.DIV
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.h3
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML

/**
 * [defaultName] pre-fills the field for a first-time author — almost always the signed-in user
 * crediting themselves, which was a whole wizard stage's worth of typing for no information
 * (MCO-310). Still editable, since a design can be someone else's.
 */
fun DIV.singleAuthorFields(data: Author.SingleAuthor? = null, defaultName: String = "") {
    label {
        htmlFor = "author-name"
        +"Author name"
    }
    input {
        id = "author-name"
        name = "authorName"
        type = InputType.text
        classes += "form-control"
        // Deliberately NOT `required`. This field lives inside a collapsed <details> on the create
        // form, and a required control the browser cannot focus blocks submission with no visible
        // message at all — the form simply does nothing. Left empty it falls back to the signed-in
        // user, which is what the section already promises (MCO-310).
        value = data?.name ?: defaultName
        placeholder = "Your name or username"
    }
    fieldError("authorName")
}

fun DIV.teamAuthorFields(data: Author.Team? = null) {
    // One blank row to start a team; an existing team shows just its members, since a blank row
    // left over at the end would be submitted empty on every save.
    val members: List<Author.TeamAuthor?> = data?.members?.takeIf { it.isNotEmpty() } ?: listOf(null)

    div {
        id = "team-members-container"
        classes += "stack stack--sm"

        members.forEachIndexed { index, author ->
            div { teamMemberRowContent(author, index) }
        }
    }

    ghostButton(small = true) { addTeamMemberButtonContent(nextIndex = members.size) }
}

/** What "+ Add Team Member" answers with: a blank row at [index], and the button for the next. */
fun addedTeamMemberFragment(index: Int): String =
    createHTML().div { teamMemberRowContent(null, index) } +
        createHTML().button(classes = buttonClasses(ButtonVariant.GHOST, small = true)) {
            addTeamMemberButtonContent(index + 1, outOfBand = true)
        }

/**
 * Asks for row [nextIndex]. The answer carries the row and this button again, out of band, asking
 * for the row after — so indices stay contiguous from 0, which `ValidateIdeaAuthorStep` relies on:
 * it stops reading members at the first gap.
 */
private fun BUTTON.addTeamMemberButtonContent(nextIndex: Int, outOfBand: Boolean = false) {
    id = "add-team-member-button"
    type = ButtonType.button
    hxGet("/designs/create/team-member-field?index=$nextIndex")
    hxTarget("#team-members-container")
    hxSwap("beforeend")
    if (outOfBand) hxOutOfBands("true")
    +"+ Add Team Member"
}

private fun DIV.teamMemberRowContent(author: Author.TeamAuthor?, index: Int) {
    classes = setOf("team-member-row", "stack", "stack--xs")

    label { +"Member name" }
    input {
        name = "teamMembers[$index][name]"
        type = InputType.text
        classes += "form-control"
        // Not `required`: the section can be collapsed, and a required field the browser cannot
        // focus blocks the whole form with no message (see singleAuthorFields). The server skips
        // a nameless row and asks for at least one member.
        value = author?.name ?: ""
        placeholder = "Team member name"
    }

    label { +"Role" }
    input {
        name = "teamMembers[$index][role]"
        type = InputType.text
        classes += "form-control"
        value = author?.role ?: ""
        placeholder = "e.g., Lead Designer"
    }
    fieldError("teamMembers[$index][role]")

    label { +"Contributions" }
    input {
        name = "teamMembers[$index][contributions]"
        type = InputType.text
        classes += "form-control"
        value = author?.contributions?.joinToString(", ") ?: ""
        placeholder = "e.g., Design, Testing (comma-separated)"
    }
    fieldError("teamMembers[$index][contributions]")
}
