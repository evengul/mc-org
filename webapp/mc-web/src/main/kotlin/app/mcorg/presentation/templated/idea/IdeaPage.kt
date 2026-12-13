package app.mcorg.presentation.templated.idea

import app.mcorg.pipeline.idea.source.DesignSources
import app.mcorg.domain.model.idea.Comment
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.model.idea.Idea
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.idea.schematics.DesignSchematics
import app.mcorg.pipeline.idea.single.DesignPageData
import app.mcorg.pipeline.idea.single.ImportWorld
import app.mcorg.pipeline.idea.single.SharingState
import app.mcorg.pipeline.idea.review.DesignReview
import app.mcorg.pipeline.idea.single.WorldShare
import app.mcorg.presentation.hxDelete
import app.mcorg.presentation.hxPut
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.OnSuccess
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.domain.idea.creditsFirst
import app.mcorg.domain.idea.isUnnamedWayName
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.firstItemUsedFasterThanMade
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.idea.noteOrNull
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionFit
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
                        designFacts(idea, canManage, page.worldShares.filter { it.shared }.map { it.worldName }, page.schematics)
                        if (user == null) visitorImport(signInHref) else designImport(idea, page.importWorlds, page.runsAnyWorld, page.importLimitedToShares)
                        designSchematic(idea, page.schematics)
                        designReferences(idea)
                        // A reviewer opening someone else's waiting design decides on it here (MCO-311,
                        // RV3), in the place its owner's Sharing would be.
                        if (user != null && page.reviewing(user)) {
                            designReview(ReviewSectionState(idea, page.review, ReviewSectionMode.Deciding))
                        } else if (canManage) {
                            designSharing(SharingState(idea, page.sharingNeeds(), page.worldShares, page.review), user)
                        }
                    }
                    div("design-page__main") {
                        designHeadpiece(page.images)
                        designMakes(page.productionModes, page.items)
                        designUses(page.productionModes, page.items)
                        designMaterials(page.materials, page.productionModes, page.items)
                        designWayImages(page.images, page.productionModes, page.items)
                        designGallery(page.images, page.productionModes)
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

/** Category, the versions it works in, where it came from, and for its owner whether it is shared: words, never a badge. */
private fun FlowContent.designFacts(idea: Idea, canManage: Boolean, sharedWith: List<String>, schematics: DesignSchematics) {
    val sourceUrl = schematics.sourceUrl
    div("design-page__block design-page__block--facts") {
        dl("design-facts") {
            dt { +"Category" }
            dd { +idea.category.label() }
            dt { +"Works in" }
            dd { worksIn(idea.worksIn) }
            // Only when it dupes something (MCO-484, D1): most designs don't, and a row saying so is noise.
            dupesText(idea.dupesTnt, idea.dupesBlocks)?.let { dupes ->
                dt { +"Dupes" }
                dd { +dupes }
            }
            // Where it came from (MCO-455), so a design taken from a post can be traced back to it.
            if (sourceUrl != null) {
                dt { +"Source" }
                dd {
                    designSourceLink(sourceUrl)
                    // A library's design page carries its logo and its third-party note (MCO-845),
                    // which already says what the world download's own note would.
                    val library = DesignSources.forUrl(sourceUrl)
                    if (schematics.worldDownloadOffered) designWorldDownloadNote(withRisk = library == null)
                    // The full note goes beside the download, in the Schematic block, when there is one.
                    library?.let { designSourceCredit(it, withRisk = !schematics.offeredAtSource) }
                }
            }
            // Who did which part (MCO-837). Only when there are any: a design without stays as it was.
            if (idea.credits.isNotEmpty()) {
                dt { +"Credits" }
                dd { designCredits(idea.credits) }
            }
            if (canManage) {
                dt { +"Visibility" }
                dd { visibilityValue(idea, sharedWith) }
            }
        }
        if (idea.description.isNotBlank()) {
            designDescription(idea.description)
        }
    }
}

/**
 * One line per range, a with-changes one muted, then the note in body text (MCO-454, R2): "1.21 and
 * later", "1.13 to 1.20.6, with changes", "Before 1.21 the hoppers …".
 */
private fun FlowContent.worksIn(versions: DesignVersions?) {
    worksInLines(versions).forEach { line ->
        span(if (line.withChanges) "design-facts__range design-facts__range--changes" else "design-facts__range") { +line.text }
    }
    versions?.noteOrNull()?.let { note -> p("design-facts__version-note") { +note } }
}

/** "Shulker box crafter: AcaciaMeow, Mangelious", one line per role, in the post's order. */
private fun FlowOrPhrasingContent.designCredits(credits: List<DesignCredit>) {
    credits.forEach { credit ->
        span("design-facts__credit") {
            +"${credit.role}: "
            if (credit.namesUnknown) span("design-facts__credit-unknown") { +"unknown" }
            else +credit.names.joinToString(", ")
        }
    }
}

private const val VISIBILITY_ID = "design-visibility"

private fun FlowOrPhrasingContent.visibilityValue(idea: Idea, sharedWith: List<String>) {
    span {
        id = VISIBILITY_ID
        +visibilityText(idea, sharedWith)
    }
}

/**
 * The page's one boxed panel and its one uppercase label: a labelled world select and the
 * primary action. A plain GET to the import review, so it works without a script and the review
 * stays reloadable (MCO-306).
 */
private fun FlowContent.designImport(idea: Idea, worlds: List<ImportWorld>, runsAnyWorld: Boolean, limitedToShares: Boolean) {
    section("design-page__block design-page__block--import design-import") {
        id = "design-import"
        sectionHeading("Import into a world")
        if (worlds.isEmpty()) {
            p("design-import__none") {
                +if (runsAnyWorld && limitedToShares) {
                    "It can go into a world it is shared with, if you run that world and it is on a version this works in. None of yours is."
                } else if (runsAnyWorld) {
                    "None of the worlds you run is on a version it works in, ${worksInText(idea.worksIn).replaceFirstChar(Char::lowercase)}."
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
                        // A world the design needs changes for is still listed, and says so (MCO-454, R2).
                        +if (world.fit == VersionFit.WITH_CHANGES) "${world.name} · ${world.version.short()} · with changes"
                        else "${world.name} · ${world.version.short()}"
                    }
                }
            }
            primaryButton(classes = "design-import__go") {
                type = ButtonType.submit
                +"Review import"
            }
            p("form-help-text") { +importHintText(idea.worksIn, limitedToShares) }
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
 * Who can see it, in words, and the actions that change it (MCO-743 frame 4). Shown to the owner
 * and to a superadmin, as IdeaEditorPlugin admits them; sharing with everyone also needs the
 * publisher role (IdeaPublisherPlugin) and everything on MCO-640's list, which is said in words with
 * the way to fix it, never as a button that refuses.
 *
 * Below that, for the creator only, the worlds it can be shared with (MCO-774). One section, so
 * every action on it answers with the whole of it and no sentence about who can see the design is
 * left stale by another.
 */
private fun FlowContent.designSharing(state: SharingState, user: TokenProfile) {
    section("design-page__block design-page__block--sharing design-sharing") {
        id = DESIGN_SHARING_ID
        sharingContent(state, user)
    }
}

/** What every action on the Sharing block answers with: the section, and the facts row it changes. */
fun designSharingFragment(state: SharingState, user: TokenProfile): String =
    createHTML().section("design-page__block design-page__block--sharing design-sharing") {
        id = DESIGN_SHARING_ID
        sharingContent(state, user)
    } + createHTML().span {
        id = VISIBILITY_ID
        hxOutOfBands("outerHTML")
        +visibilityText(state.idea, state.sharedWorldNames())
    }

private fun SharingState.sharedWorldNames(): List<String> = worlds.filter { it.shared }.map { it.worldName }

/** The facts row's one word or phrase: everyone, the worlds it is shared with, or nobody. */
internal fun visibilityText(idea: Idea, sharedWith: List<String>): String = when {
    idea.visibility == IdeaVisibility.PUBLIC -> "Shared with the community"
    idea.visibility == IdeaVisibility.PENDING_REVIEW -> "Waiting for review"
    sharedWith.isNotEmpty() -> "Shared with ${sharedWith.joinToString(", ")}"
    else -> "Private"
}

private fun SECTION.sharingContent(state: SharingState, user: TokenProfile) {
    val idea = state.idea
    sectionHeading("Sharing", classes = "design-page__heading")
    communitySharing(idea, user, state.needs, state.sharedWorldNames(), state.review)
    if (idea.createdBy == user.id) worldSharing(idea, state.worlds)
}

private fun SECTION.communitySharing(
    idea: Idea,
    user: TokenProfile,
    needs: List<SharingNeed>,
    sharedWith: List<String>,
    review: DesignReview,
) {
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
    val isCreator = idea.createdBy == user.id
    val owner = if (isCreator) "you" else "its owner"
    val whoCanSee = if (sharedWith.isEmpty()) "only $owner can see it and import it"
        else "only $owner and the members of ${sharedWith.joinToString(", ")} can see it and import it"
    // Board R2 (MCO-311): waiting, and the one way back out. Editing stays open.
    if (idea.visibility == IdeaVisibility.PENDING_REVIEW) {
        p("design-sharing__state") {
            b { +"Waiting for review." }
            val submitted = review.open?.submittedAt?.let { " on ${it.format(DATE)}" }.orEmpty()
            +" ${if (isCreator) "You" else "Its owner"} submitted it$submitted. Until a reviewer approves it, $whoCanSee."
        }
        if (isCreator) {
            ghostButton(small = true, classes = "design-sharing__action") {
                type = ButtonType.button
                hxPatch(Link.Ideas.single(idea.id) + "/review/withdraw")
                hxTarget("#$DESIGN_SHARING_ID")
                hxSwap("outerHTML")
                +"Withdraw"
            }
        }
        return
    }
    p("design-sharing__state") {
        if (sharedWith.isEmpty()) {
            b { +"Private." }
            +" Only ${owner} can see it and import it."
        } else {
            b { +"Shared with ${sharedWith.joinToString(", ")}." }
            +" Only ${owner} and the members of ${if (sharedWith.size == 1) "that world" else "those worlds"} can see it and import it."
        }
    }
    // Board R3: the reviewer's reason stays until the author submits again. Only the author reads it.
    val sentBack = review.sentBack?.takeIf { isCreator }
    if (sentBack != null) {
        div("callout callout--info design-sharing__sent-back") {
            div("callout__body") {
                p("callout__lead") { +"A reviewer sent it back on ${sentBack.decidedAt.format(DATE)}" }
                p { +sentBack.reason }
            }
        }
    }
    when {
        needs.isNotEmpty() -> {
            p("design-sharing__state") { +sharingNeedsSentence(needs) }
            linkButton(ButtonVariant.SECONDARY, href = Link.Ideas.single(idea.id) + "/edit", classes = "design-sharing__action") {
                +"Edit design"
            }
        }

        user.isIdeaReviewer -> {
            p("design-sharing__note") { +"It has everything sharing needs." }
            secondaryButton(classes = "design-sharing__action") {
                type = ButtonType.button
                hxPatch(Link.Ideas.single(idea.id) + "/public")
                hxTarget("#$DESIGN_SHARING_ID")
                hxSwap("outerHTML")
                +"Share with the community"
            }
        }

        // Board R1 (MCO-311): an author without the role asks a reviewer instead of meeting a
        // dead end. Submitting is the author's call alone (IdeaOwnerPlugin).
        !isCreator -> p("design-sharing__note") { +"Its owner can submit it for review." }

        sentBack != null -> div("design-sharing__actions") {
            linkButton(ButtonVariant.SECONDARY, href = Link.Ideas.single(idea.id) + "/edit") { +"Edit design" }
            submitForReviewButton(idea.id, "Submit again", ghost = true)
        }

        else -> {
            p("design-sharing__note") { +"It has everything sharing needs. A reviewer looks at it before it goes on the hub." }
            submitForReviewButton(idea.id, "Submit for review", ghost = false)
        }
    }
}

private fun FlowContent.submitForReviewButton(ideaId: Int, label: String, ghost: Boolean) {
    val configure: BUTTON.() -> Unit = {
        type = ButtonType.button
        hxPatch(Link.Ideas.single(ideaId) + "/review")
        hxTarget("#$DESIGN_SHARING_ID")
        hxSwap("outerHTML")
        +label
    }
    if (ghost) ghostButton(classes = "design-sharing__action", block = configure)
    else secondaryButton(classes = "design-sharing__action", block = configure)
}

/**
 * The creator's worlds, each with the one action that applies (MCO-774). Unlike the community
 * share, nothing on MCO-640's list is needed: a world sharing a half-finished design with itself
 * is the point. A world the creator has left keeps its share until they withdraw it.
 */
private fun SECTION.worldSharing(idea: Idea, worlds: List<WorldShare>) {
    div("design-sharing__worlds") {
        id = "design-world-shares"
        sectionHeading("Your worlds", level = 3)
        if (worlds.isEmpty()) {
            p("design-sharing__note") { +"Join or create a world to share this design with the people you play with." }
            return@div
        }
        p("design-sharing__note") {
            +if (idea.visibility == IdeaVisibility.PUBLIC) {
                "Everyone can see it now. A world you share it with keeps it if you make it private again."
            } else {
                "Members of a world you share it with can open it and import it there. Nobody else can."
            }
        }
        ul("design-sharing__world-list") {
            worlds.forEach { world ->
                li("design-sharing__world") {
                    span("design-sharing__world-name") {
                        +world.worldName
                        if (!world.creatorIsMember) {
                            span("design-sharing__world-note") { +" · you left" }
                        }
                    }
                    val href = Link.Ideas.single(idea.id) + "/shares/${world.worldId}"
                    when {
                        world.shared -> ghostButton(small = true) {
                            type = ButtonType.button
                            hxDelete(href)
                            hxTarget("#$DESIGN_SHARING_ID")
                            hxSwap("outerHTML")
                            attributes["aria-label"] = "Stop sharing with ${world.worldName}"
                            +"Stop sharing"
                        }
                        world.creatorIsMember -> secondaryButton(small = true) {
                            type = ButtonType.button
                            hxPut(href)
                            hxTarget("#$DESIGN_SHARING_ID")
                            hxSwap("outerHTML")
                            attributes["aria-label"] = "Share with ${world.worldName}"
                            +"Share"
                        }
                    }
                }
            }
        }
    }
}

/** What MCO-640's list still misses, from what the page has already read. */
internal fun DesignPageData.sharingNeeds(): List<SharingNeed> = sharingNeeds(
    hasMaterials = materials.isNotEmpty() || productionModes.any { it.isBuildTime && it.requirements.isNotEmpty() },
    versions = idea.worksIn,
    hasCredit = idea.author != null,
    hasSource = schematics.sourceUrl != null,
    creditedToCreator = idea.author.creditsFirst(schematics.creatorName),
    usesMoreThanItMakes = firstItemUsedFasterThanMade(productionModes.map { it.rates to it.uses }) != null,
    unnamedWays = productionModes.size > 1 && productionModes.any { isUnnamedWayName(it.name) },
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
                    linkButton(ButtonVariant.SECONDARY, href = signInHref) { +"Sign in to comment" }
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
        // inline-forms.js hides the rating's Clear again on the reset.
        hxOnSuccess(OnSuccess.Reset)

        fieldSet("design-rating") {
            legend("form-label") { +"Rating (optional)" }
            div("design-rating__options") {
                for (i in 1..5) {
                    label("design-rating__option") {
                        radioInput(classes = "idea-rating-input design-rating__input") {
                            name = "rating"
                            value = "$i"
                        }
                        span("design-rating__face") { +"$i" }
                    }
                }
                ghostButton(small = true, classes = "idea-comment-reset--hidden") {
                    id = "idea-comment-reset-rating-button"
                    type = ButtonType.button
                    attributes["data-rating-clear"] = ""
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
