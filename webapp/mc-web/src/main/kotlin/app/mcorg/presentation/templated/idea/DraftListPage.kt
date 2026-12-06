package app.mcorg.presentation.templated.idea

import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.idea.createwizard.DraftWizardStage
import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.idea.IdeaDraft
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.draft.name
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.emptyState
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.ButtonType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span


fun draftListPage(
    user: TokenProfile,
    drafts: List<IdeaDraft>
): String = pageShell(
    pageTitle = "My drafts",
    user = user,
) {
    appHeader(
        user = user,
        back = HeaderBack("/designs", "Designs"),
        pageName = "My drafts",
        breadcrumbBlock = {
            link("Designs", "/designs").current("My drafts")
        }
    )
    main {
        container {
            pageHeading(title = "My drafts", titleInHeader = true) {
                linkButton(ButtonVariant.PRIMARY) {
                    href = "#"
                    attributes["hx-post"] = "/designs/create"
                    attributes["hx-swap"] = "none"
                    +"New design"
                }
            }

            div {
                id = "draft-list"
                if (drafts.isEmpty()) {
                    // A fallback, not a state you can navigate to: `handleGetDraftList`
                    // redirects to a fresh draft's editor when the list is empty, so this
                    // page is only rendered with rows. Kept because the function's contract
                    // takes any list, and styled because it was not.
                    emptyState(
                        heading = "No drafts yet",
                        body = "Start a new draft to add a design.",
                    )
                } else {
                    drafts.forEach { draft ->
                        draftCard(draft)
                    }
                }
            }
        }
    }
}

fun kotlinx.html.FlowContent.draftCard(draft: IdeaDraft) {
    div("draft-card") {
        id = "draft-${draft.id}"
        div("draft-card__header") {
            div {
                h2("draft-card__name") {
                    +(draft.name ?: "Untitled draft")
                }
                p("draft-card__meta") {
                    span { +"Stage: ${draftStageLabel(draft.currentStage)}" }
                    span { +" · " }
                    span { +"Updated ${draft.updatedAt.formatAsRelative()}" }
                }
            }
        }
        div("draft-card__actions") {
            linkButton(ButtonVariant.SECONDARY, small = true) {
                href = "/designs/drafts/${draft.id}/edit"
                +"Continue editing"
            }
            if (draft.sourceIdeaId != null) {
                ghostButton(small = true) {
                    type = ButtonType.button
                    attributes["hx-delete"] = "/designs/drafts/${draft.id}"
                    hxTarget("#draft-${draft.id}")
                    hxSwap("outerHTML")
                    attributes["hx-confirm"] = "Cancel editing? The design will be restored and made visible again. Your changes will be lost."
                    +"Cancel editing"
                }
            } else {
                dangerButton(small = true) {
                    type = ButtonType.button
                    attributes["hx-delete"] = "/designs/drafts/${draft.id}"
                    hxTarget("#draft-${draft.id}")
                    hxSwap("outerHTML")
                    attributes["hx-confirm"] = "Discard this draft?"
                    +"Discard"
                }
            }
        }
    }
}

/** The wizard's own name for a stage; the stored value is the enum's name. */
internal fun draftStageLabel(stored: String): String =
    DraftWizardStage.entries.firstOrNull { it.name == stored }?.displayName
        ?: stored.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
