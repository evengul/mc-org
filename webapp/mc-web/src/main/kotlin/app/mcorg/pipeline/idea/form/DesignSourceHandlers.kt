package app.mcorg.pipeline.idea.form

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import app.mcorg.pipeline.idea.schematics.parseDesignFormFilesOfPostedWays
import app.mcorg.pipeline.idea.schematics.parseFilesAtSource
import app.mcorg.pipeline.idea.source.SOURCE_IMAGE_PARAM
import app.mcorg.presentation.hxPartial
import app.mcorg.presentation.templated.idea.createwizard.DESIGN_LIBRARY_BUTTON_ID
import kotlinx.html.stream.createHTML
import app.mcorg.pipeline.idea.schematics.parseSourceUrl
import app.mcorg.pipeline.idea.schematics.parseWorldDownloadAtSource
import app.mcorg.pipeline.idea.source.SourceHit
import app.mcorg.pipeline.idea.source.DesignSources
import app.mcorg.pipeline.idea.source.SOURCE_KEY_PARAM
import app.mcorg.pipeline.idea.source.SOURCE_NAME_PARAM
import app.mcorg.pipeline.idea.source.filledFrom
import app.mcorg.pipeline.minecraftfiles.GetSupportedVersionsStep
import app.mcorg.presentation.templated.idea.createwizard.SourceNotice
import app.mcorg.presentation.templated.idea.createwizard.designFormFragment
import app.mcorg.presentation.templated.idea.createwizard.designSourceResults
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond

/*
 * Filling a design from a source (MCO-845). The source is called here, while a player searches or
 * picks, and nowhere a design is only read.
 */

/**
 * GET /designs/create/source/search?q= — the source's designs matching `q`, as a list to pick from.
 * A link to one of its designs finds that design.
 */
suspend fun ApplicationCall.handleSearchDesignSource() {
    val query = request.queryParameters["q"]?.trim().orEmpty()
    val linked = DesignSources.all.firstNotNullOfOrNull { source -> source.keyOf(query)?.let { source to it } }
    // A pasted link names its own library; otherwise the one whose search was typed in.
    val source = linked?.first ?: DesignSources.named(request.queryParameters[SOURCE_NAME_PARAM]) ?: DesignSources.all.first()
    val hits = when {
        query.isEmpty() -> emptyList()
        linked != null -> when (val design = source.design(linked.second)) {
            is Result.Failure -> null
            is Result.Success -> listOf(design.value.let { SourceHit(it.key, it.name, uploader = null, versions = emptyList(), downloads = null) })
        }
        else -> source.search(query).getOrNull()
    }
    respondHtml(designSourceResults(source, hits, query))
}

/** POST /designs/create/source — fills a new design's form from a pick or a pasted Source link. */
suspend fun ApplicationCall.handleFillNewDesignFromSource() = fillFromSource(ideaId = null)

/** POST /designs/{ideaId}/edit/source — a pasted Source link on an existing design. The route carries IdeaEditorPlugin. */
suspend fun ApplicationCall.handleFillDesignFromSource() = fillFromSource(ideaId = getIdeaId())

/**
 * The form as posted, filled from the design a pick names or the Source link points at, and drawn
 * again in place. A Source that is no library's design page answers 204, which htmx leaves alone, so
 * typing an ordinary link changes nothing.
 *
 * When the source fails or does not know the design, the form comes back as it was posted, with the
 * library's link as its Source and a sentence saying so, so the player can carry on by hand.
 */
private suspend fun ApplicationCall.fillFromSource(ideaId: Int?) {
    val user = getUser()
    val params = receiveParameters()
    val picked = DesignSources.named(params[SOURCE_NAME_PARAM])?.let { source -> params[SOURCE_KEY_PARAM]?.trim()?.let { source to it } }
    val linked = parseSourceUrl(params)?.let { url -> DesignSources.forUrl(url)?.let { source -> source.keyOf(url)?.let { source to it } } }
    val (source, key) = (picked ?: linked)
        // A picked key becomes the Source link, so it must be one the source's own links have.
        ?.takeIf { (source, key) -> source.keyOf(source.pageUrl(key)) == key }
        ?: run { respond(HttpStatusCode.NoContent); return }

    val posted = parseDesignForm(params, user.minecraftUsername, keepEmptyWays = true)
    val files = parseDesignFormFilesOfPostedWays(params)
    val design = source.design(key).getOrNull()

    val data = design?.let { posted.filledFrom(it, onlyBlanks = ideaId != null) } ?: posted
    val notice = if (design == null) SourceNotice.Failed(source)
        else SourceNotice.Filled(source, design.name, design.pageUrl, onlyBlanks = ideaId != null, copiesImage = design.previewImageUrl != null)
    val form = editForm(ideaId, data, files.renumberedFor(data)).copy(
        sourceUrl = source.pageUrl(key),
        // The library hosts the file: Seam keeps the link, never a copy (MCO-845).
        filesAtSource = true,
        worldDownloadAtSource = parseWorldDownloadAtSource(params),
        // This design's image or none: an earlier pick's must not end up on another design.
        sourceImageUrl = design?.previewImageUrl,
        sourceNotice = notice,
        library = postedLibrary(ideaId, params),
    )
    respondHtml(
        designFormFragment(
            form = form,
            supportedVersions = GetSupportedVersionsStep.getSupportedVersions(),
            itemNames = formItemNames(data),
            errors = emptyList(),
            defaultAuthorName = user.minecraftUsername,
        )
    )
}

/**
 * POST /designs/create/library — the library button on a new design's title line (MCO-884): the
 * form as posted, drawn again with that library's search open and focused, and the button removed.
 * Nothing is asked of the library until the player searches.
 */
suspend fun ApplicationCall.handleOpenDesignLibrary() {
    val user = getUser()
    val params = receiveParameters()
    val library = postedLibrary(ideaId = null, params) ?: run { respond(HttpStatusCode.NoContent); return }
    val data = parseDesignForm(params, user.minecraftUsername, keepEmptyWays = true)
    val files = parseDesignFormFilesOfPostedWays(params)
    val sourceUrl = parseSourceUrl(params)
    val form = editForm(ideaId = null, data, files.renumberedFor(data)).copy(
        sourceUrl = sourceUrl ?: params[SOURCE_PARAM]?.trim(),
        filesAtSource = parseFilesAtSource(params) || DesignSources.forUrl(sourceUrl) != null,
        worldDownloadAtSource = parseWorldDownloadAtSource(params),
        sourceImageUrl = params[SOURCE_IMAGE_PARAM]?.takeIf { url -> DesignSources.all.any { it.isPreviewImage(url) } },
        library = library,
        focusLibrary = true,
    )
    val formHtml = designFormFragment(
        form = form,
        supportedVersions = GetSupportedVersionsStep.getSupportedVersions(),
        itemNames = formItemNames(data),
        errors = emptyList(),
        defaultAuthorName = user.minecraftUsername,
    )
    // The button has done its job: one library open at a time, and it is the one on the page.
    respondHtml(formHtml + createHTML().hxPartial("#$DESIGN_LIBRARY_BUTTON_ID", swap = "outerHTML") {})
}
