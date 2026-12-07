package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.idea.Comment
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.single.DesignPageData
import app.mcorg.pipeline.idea.single.ImportWorld
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.dangerZone
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.utils.formatAsRelative
import app.mcorg.presentation.templated.utils.label
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.html.*
import kotlinx.html.stream.createHTML

/**
 * A design's page (MCO-644, board "A · A design" of the MCO-743 canvas): get it into a world
 * first, then what it makes, then what it costs.
 *
 * The page is two columns at desktop width, a main column and a 360 px aside, and one column on
 * a phone, where the aside's blocks are slotted between the main column's by CSS `order`
 * (`pages/design-page.css`). The aside comes first in the source, so a screen reader meets the
 * facts and the import panel right after the heading on either width.
 */
fun ideaPage(
    user: TokenProfile?,
    page: DesignPageData,
    /** Where each "Sign in to …" goes, returning here (MCO-691). */
    signInHref: String,
): String = pageShell(
    pageTitle = page.idea.name,
    user = user,
    // What is shared is what people search for (MCO-669); a private design is never indexed.
    indexable = page.idea.visibility == IdeaVisibility.PUBLIC,
) {
    val idea = page.idea
    val canManage = user != null && (user.id == idea.createdBy || user.isSuperAdmin)
    appHeader(user = user, back = HeaderBack("/designs", "Designs"), signInHref = signInHref) {
        link("Designs", "/designs").current(idea.name)
    }
    main {
        container {
            div("design-page") {
                designHeading(idea, canManage)
                div("design-page__cols") {
                    div("design-page__aside") {
                        designFacts(idea, canManage)
                        if (user == null) visitorImport(signInHref) else designImport(idea, page.importWorlds, page.runsAnyWorld)
                        designReferences(idea)
                        if (canManage) designSharing(idea, user, page.sharingNeeds())
                    }
                    div("design-page__main") {
                        designMakes(page.productionModes, page.items)
                        designMaterials(page.materials, page.productionModes, page.items)
                        designComments(user, idea, page.comments, signInHref)
                        // Only the creator may delete (IdeaOwnerPlugin); a superadmin may Edit.
                        if (user != null && user.id == idea.createdBy) designDelete(page)
                    }
                }
            }
        }
    }
}

private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** One h1 and one meta line (MCO-721): who made it, and when it was added. */
private fun FlowContent.designHeading(idea: Idea, canManage: Boolean) {
    pageHeading(
        idea.name,
        // A credit nobody has given yet is left out, not guessed (MCO-640).
        meta = listOfNotNull(idea.author?.creditAtLineStart(), idea.createdAt.format(DATE)).joinToString(" · "),
        actions = if (!canManage) null else {
            {
                // A plain link: editing changes nothing until Save, and the design stays visible
                // throughout (MCO-640).
                linkButton(ButtonVariant.SECONDARY, href = Link.Ideas.single(idea.id) + "/edit", small = true) {
                    id = "design-edit"
                    +"Edit"
                }
            }
        },
    )
}

/** Category, the versions it works in, and for its owner whether it is shared: words, never a badge. */
private fun FlowContent.designFacts(idea: Idea, canManage: Boolean) {
    div("design-page__block design-page__block--facts") {
        dl("design-facts") {
            dt { +"Category" }
            dd { +idea.category.label() }
            dt { +"Works in" }
            dd { +worksInText(idea.worksInVersionRange) }
            if (canManage) {
                dt { +"Visibility" }
                dd { visibilityValue(idea) }
            }
        }
        if (idea.description.isNotBlank()) {
            p("design-facts__description") { +idea.description }
        }
    }
}

private const val VISIBILITY_ID = "design-visibility"

private fun FlowOrPhrasingContent.visibilityValue(idea: Idea) {
    span {
        id = VISIBILITY_ID
        +if (idea.visibility == IdeaVisibility.PUBLIC) "Shared" else "Private"
    }
}

/**
 * The page's one boxed panel and its one uppercase label: a labelled world select and the
 * primary action. A plain GET to the import review, so it works without a script and the review
 * stays reloadable (MCO-306).
 */
private fun FlowContent.designImport(idea: Idea, worlds: List<ImportWorld>, runsAnyWorld: Boolean) {
    section("design-page__block design-page__block--import design-import") {
        id = "design-import"
        sectionHeading("Import into a world")
        if (worlds.isEmpty()) {
            p("design-import__none") {
                +if (runsAnyWorld) {
                    "None of the worlds you run is on a version it works in, ${worksInText(idea.worksInVersionRange).replaceFirstChar(Char::lowercase)}."
                } else {
                    "You don't run a world yet. Once you do, it can go in from here."
                }
            }
            return@section
        }
        form(action = Link.Ideas.single(idea.id) + "/import/review", method = FormMethod.get, classes = "design-import__form") {
            label("form-label") {
                htmlFor = "design-import-world"
                +"World"
            }
            select("form-control") {
                id = "design-import-world"
                name = "worldId"
                required = true
                worlds.forEach { world ->
                    option {
                        value = world.id.toString()
                        +"${world.name} · ${world.version.short()}"
                    }
                }
            }
            primaryButton(classes = "design-import__go") {
                type = ButtonType.submit
                +"Review import"
            }
            p("form-help-text") { +importHintText(idea.worksInVersionRange) }
        }
    }
}

/**
 * The import panel for someone not signed in (MCO-743 S3): no world select, which would have to
 * name worlds, and a way in that comes back to this design.
 */
private fun FlowContent.visitorImport(signInHref: String) {
    section("design-page__block design-page__block--import design-import") {
        id = "design-import"
        sectionHeading("Import into a world")
        p("design-import__none") { +"Seam turns its materials into a gathering plan in one of your worlds." }
        linkButton(ButtonVariant.PRIMARY, href = signInHref, classes = "design-import__go") {
            +"Sign in to import"
        }
    }
}

/** The reference links, the one real use "Design details" had. Free text, so only URLs link. */
private fun FlowContent.designReferences(idea: Idea) {
    val refs = (idea.categoryData["references"] as? CategoryValue.MultiSelectValue)
        ?.values?.filter { it.isNotBlank() }.orEmpty()
    if (refs.isEmpty()) return
    section("design-page__block design-page__block--reference design-reference") {
        sectionHeading("Reference", classes = "design-page__heading")
        ul("design-reference__list") {
            refs.forEach { entry ->
                li {
                    if (entry.isLinkable()) {
                        a(href = entry) {
                            attributes["rel"] = "noopener noreferrer nofollow"
                            attributes["target"] = "_blank"
                            +entry.removePrefix("https://").removePrefix("http://").removePrefix("www.")
                        }
                    } else {
                        span { +entry }
                    }
                }
            }
        }
    }
}

// --- Sharing ----------------------------------------------------------------------------------

const val DESIGN_SHARING_ID = "design-sharing"

/**
 * Who can see it, in words, and the one action that changes it (MCO-743 frame 4). Shown to the
 * owner and to a superadmin, as IdeaEditorPlugin admits them; sharing also needs the publisher
 * role (IdeaPublisherPlugin) and everything on MCO-640's list, which is said in words with the way
 * to fix it, never as a button that refuses.
 */
private fun FlowContent.designSharing(idea: Idea, user: TokenProfile, needs: List<SharingNeed>) {
    section("design-page__block design-page__block--sharing design-sharing") {
        id = DESIGN_SHARING_ID
        sharingContent(idea, user, needs)
    }
}

/** What Share and Make it private answer with: the section, and the facts row it changes. */
fun designSharingFragment(idea: Idea, user: TokenProfile, needs: List<SharingNeed>): String =
    createHTML().section("design-page__block design-page__block--sharing design-sharing") {
        id = DESIGN_SHARING_ID
        sharingContent(idea, user, needs)
    } + createHTML().span {
        id = VISIBILITY_ID
        hxOutOfBands("outerHTML")
        +if (idea.visibility == IdeaVisibility.PUBLIC) "Shared" else "Private"
    }

private fun SECTION.sharingContent(idea: Idea, user: TokenProfile, needs: List<SharingNeed>) {
    sectionHeading("Sharing", classes = "design-page__heading")
    if (idea.visibility == IdeaVisibility.PUBLIC) {
        p("design-sharing__state") {
            b { +"Shared with the community." }
            +" Everyone on Seam can find and import it."
        }
        ghostButton(small = true, classes = "design-sharing__action") {
            type = ButtonType.button
            hxPatch(Link.Ideas.single(idea.id) + "/private")
            hxTarget("#$DESIGN_SHARING_ID")
            hxSwap("outerHTML")
            +"Make it private again"
        }
        return
    }
    p("design-sharing__state") {
        b { +"Private." }
        +if (idea.createdBy == user.id) " Only you can see it and import it." else " Only its owner can see it and import it."
    }
    when {
        !user.isIdeaCreator ->
            p("design-sharing__note") { +"Sharing with the community is limited to reviewers while Seam is small." }

        needs.isNotEmpty() -> {
            p("design-sharing__state") { +sharingNeedsSentence(needs) }
            linkButton(ButtonVariant.SECONDARY, href = Link.Ideas.single(idea.id) + "/edit", classes = "design-sharing__action") {
                +"Edit design"
            }
        }

        else -> {
            p("design-sharing__note") { +"It has everything sharing needs." }
            secondaryButton(classes = "design-sharing__action") {
                type = ButtonType.button
                hxPatch(Link.Ideas.single(idea.id) + "/public")
                hxTarget("#$DESIGN_SHARING_ID")
                hxSwap("outerHTML")
                +"Share with the community"
            }
        }
    }
}

/** What MCO-640's list still misses, from what the page has already read. */
internal fun DesignPageData.sharingNeeds(): List<SharingNeed> = sharingNeeds(
    hasMaterials = materials.isNotEmpty() || productionModes.any { it.isBuildTime && it.requirements.isNotEmpty() },
    hasVersionRange = idea.worksInVersionRange != null,
    hasCredit = idea.author != null,
)

// --- Comments ---------------------------------------------------------------------------------

/** A disclosure, closed: most designs have none, and the page is for deciding to import. */
private fun FlowContent.designComments(user: TokenProfile?, idea: Idea, comments: List<Comment>, signInHref: String) {
    details("design-page__block design-page__block--comments design-disclosure") {
        id = "design-comments"
        summary("design-disclosure__summary") {
            span("design-disclosure__text") {
                sectionHeading("Comments", classes = "design-page__heading")
                commentCountLine(comments.size)
            }
        }
        div("design-disclosure__body") {
            div {
                id = "idea-comment-input-section"
                if (user == null) {
                    // Read, but not written, signed out (MCO-691).
                    linkButton(ButtonVariant.SECONDARY, href = signInHref, small = true) { +"Sign in to comment" }
                } else if (comments.any { it.commenterId == user.id }) {
                    p("design-comments__done") { +"You have already commented on this design." }
                } else {
                    ideaCommentForm(idea.id)
                }
            }
            ul("idea-comments-list") {
                id = "idea-comments-list"
                comments.forEach { comment ->
                    li {
                        ideaCommentItem(comment, canDelete = user != null && canDeleteComment(user, idea.createdBy, comment))
                    }
                }
            }
        }
    }
}

private fun FlowContent.ideaCommentForm(ideaId: Int) {
    form(classes = "idea-comment-form") {
        encType = FormEncType.applicationXWwwFormUrlEncoded
        hxPost(Link.Ideas.single(ideaId) + "/comments")
        hxTarget("#idea-comments-list")
        hxSwap("afterbegin")
        hxOnSuccess("this.reset(); document.getElementById('idea-comment-reset-rating-button').classList.add('idea-comment-reset--hidden');")

        fieldSet("design-rating") {
            legend("form-label") { +"Rating (optional)" }
            div("design-rating__options") {
                for (i in 1..5) {
                    label("design-rating__option") {
                        radioInput(classes = "idea-rating-input design-rating__input") {
                            name = "rating"
                            value = "$i"
                            onClick = "document.getElementById('idea-comment-reset-rating-button').classList.remove('idea-comment-reset--hidden');"
                        }
                        span("design-rating__face") { +"$i" }
                    }
                }
                ghostButton(small = true, classes = "idea-comment-reset--hidden") {
                    id = "idea-comment-reset-rating-button"
                    type = ButtonType.button
                    onClick = "document.querySelectorAll('.idea-rating-input').forEach(i => i.checked = false); this.classList.add('idea-comment-reset--hidden');"
                    +"Clear"
                }
            }
        }

        label("form-label") {
            htmlFor = "idea-comment-input-textarea"
            +"Comment"
        }
        textArea(classes = "form-control idea-comment-form__textarea") {
            id = "idea-comment-input-textarea"
            placeholder = "Built it? Say how it went."
            name = "content"
        }

        div("idea-comment-form__footer") {
            primaryButton {
                type = ButtonType.submit
                +"Post"
            }
        }
    }
}

private const val COMMENT_COUNT_ID = "design-comments-count"

private fun commentCountText(count: Int) = when (count) {
    0 -> "None yet"
    1 -> "1 comment"
    else -> "$count comments"
}

private fun FlowContent.commentCountLine(count: Int) {
    span("design-disclosure__line") {
        id = COMMENT_COUNT_ID
        +commentCountText(count)
    }
}

/** The Comments summary's count, for the responses to posting and deleting a comment. */
fun designCommentCountOob(count: Int): String = createHTML().span("design-disclosure__line") {
    id = COMMENT_COUNT_ID
    hxOutOfBands("outerHTML")
    +commentCountText(count)
}

fun ideaCommentFormOob(ideaId: Int): String =
    createHTML().div {
        id = "idea-comment-input-section"
        hxOutOfBands("outerHTML")
        ideaCommentForm(ideaId)
    }

fun ideaAlreadyCommentedOob(): String =
    createHTML().div {
        id = "idea-comment-input-section"
        hxOutOfBands("outerHTML")
        p("design-comments__done") { +"You have already commented on this design." }
    }

/** Mirrors IdeaCommentAuthorPlugin: the commenter, the design's creator, or a superadmin. */
fun canDeleteComment(user: TokenProfile, ideaCreatedBy: Int, comment: Comment): Boolean =
    comment.commenterId == user.id || ideaCreatedBy == user.id || user.isSuperAdmin

fun LI.ideaCommentItem(comment: Comment, canDelete: Boolean) {
    id = "idea-comment-${comment.id}"
    classes += "idea-comment"
    div("idea-comment__header") {
        div("idea-comment__author-row") {
            span("idea-comment__author") { +comment.commenterName }
            when (comment) {
                is Comment.RatedTextComment -> comment.rating
                is Comment.RatingComment -> comment.rating
                is Comment.TextComment -> null
            }?.let { rating ->
                span("idea-comment__rating") { +" · rated $rating of 5" }
            }
        }
        p("idea-comment__date") { +comment.createdAt.formatAsRelative() }
    }
    when (comment) {
        is Comment.TextComment -> comment.content
        is Comment.RatingComment -> null
        is Comment.RatedTextComment -> comment.content
    }?.let { content ->
        p("idea-comment__content") { +content }
    }
    div("idea-comment__actions") {
        if (canDelete) {
            ghostButton(small = true) {
                hxDeleteWithConfirm(
                    url = Link.Ideas.single(comment.ideaId) + "/comments/${comment.id}",
                    title = "Delete comment",
                    confirmLabel = "Delete",
                    description = "The comment is deleted for everyone.",
                    warning = ""
                )
                hxTarget("#idea-comment-${comment.id}")
                hxSwap("delete")
                +"Delete"
            }
        }
    }
}

// --- Delete -----------------------------------------------------------------------------------

/** The last section (MCO-730), and the page's only red. The confirm is tier 1: type the name. */
private fun FlowContent.designDelete(page: DesignPageData) {
    val sentence = designDeletionSentence(
        materials = page.materialCount(),
        outputs = page.outputCount(),
        importedProjects = page.importedProjects,
    )
    div("design-page__block design-page__block--delete") {
        dangerZone("Delete design", sentence, id = "design-delete") {
            dangerButton {
                hxDeleteWithConfirm(
                    url = Link.Ideas.single(page.idea.id),
                    title = "Delete design",
                    confirmLabel = "Delete design",
                    description = sentence,
                    confirmText = page.idea.name,
                )
                hxSwap("none")
                +"Delete design"
            }
        }
    }
}

/** Distinct materials: the base list, or across the build variants that replace it. */
internal fun DesignPageData.materialCount(): Int =
    materials.map { it.itemId }.toSet()
        .ifEmpty { productionModes.filter { it.isBuildTime }.flatMap { it.requirements.keys }.toSet() }
        .size

/** Distinct items it makes, across every mode. */
internal fun DesignPageData.outputCount(): Int =
    productionModes.flatMap { it.rates.keys }.toSet().size
