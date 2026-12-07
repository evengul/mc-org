package app.mcorg.presentation.templated.idea

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.needsSentence
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.Link
import kotlinx.html.ButtonType
import kotlinx.html.DIV
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.span
import kotlinx.html.stream.createHTML

/**
 * Whether a design is shared, and the way to change it, on its detail page (MCO-291, MCO-640).
 *
 * Only the owner (or a superadmin) sees anything here: for everyone else a design's visibility is
 * not their business.
 *
 * A private design offers Share only when it has everything sharing needs ([needs] is empty);
 * otherwise it says what is missing rather than offering a button that refuses. Sharing also needs
 * the publishing role, so a creator without it sees why the button is absent. A shared design can
 * always be made private again.
 */
fun FlowContent.ideaVisibilityControl(idea: Idea, user: TokenProfile, needs: List<SharingNeed>) {
    div("idea-visibility") {
        id = IDEA_VISIBILITY_ID
        visibilityContent(idea, user, needs)
    }
}

/** Same control as an HTMX fragment, for the response to Share or Make private. */
fun ideaVisibilityControlFragment(idea: Idea, user: TokenProfile, needs: List<SharingNeed>): String =
    createHTML().div("idea-visibility") {
        id = IDEA_VISIBILITY_ID
        visibilityContent(idea, user, needs)
    }

const val IDEA_VISIBILITY_ID = "idea-visibility"

private fun DIV.visibilityContent(idea: Idea, user: TokenProfile, needs: List<SharingNeed>) {
    val isOwner = idea.createdBy == user.id || user.isSuperAdmin
    if (!isOwner) return

    when {
        idea.visibility == IdeaVisibility.PUBLIC -> {
            span("idea-visibility__state") { +"Shared with the community" }
            ghostButton(small = true) {
                type = ButtonType.button
                hxPatch(Link.Ideas.single(idea.id) + "/private")
                hxTarget("#$IDEA_VISIBILITY_ID")
                hxSwap("outerHTML")
                +"Make private"
            }
        }

        !user.isIdeaCreator -> span("idea-visibility__state") {
            +"Private · you don't have permission to share with the community"
        }

        // "Private · Needs: a material list, a version range" — what is missing, in place of a
        // Share button that would refuse.
        needs.isNotEmpty() -> {
            span("idea-visibility__state") { +"Private · " }
            span("idea-visibility__needs") { +needs.needsSentence() }
        }

        else -> secondaryButton {
            type = ButtonType.button
            hxPatch(Link.Ideas.single(idea.id) + "/public")
            hxTarget("#$IDEA_VISIBILITY_ID")
            hxSwap("outerHTML")
            +"Share with the community"
        }
    }
}
