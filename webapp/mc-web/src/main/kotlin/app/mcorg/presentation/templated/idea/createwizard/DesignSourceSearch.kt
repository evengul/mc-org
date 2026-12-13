package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.logging.redacted
import app.mcorg.pipeline.idea.source.DesignSource
import app.mcorg.pipeline.idea.source.DesignSources
import app.mcorg.pipeline.idea.source.SourceHit
import app.mcorg.pipeline.idea.source.SOURCE_IMAGE_PARAM
import app.mcorg.pipeline.idea.source.SOURCE_KEY_PARAM
import app.mcorg.pipeline.idea.source.SOURCE_NAME_PARAM
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.sectionHeading
import kotlinx.html.ButtonType
import kotlinx.html.HTMLTag
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.summary
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.img
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.ul

/*
 * "Start from a design on RedenMC" (MCO-845): the top of a new design's form, once the player asks
 * for it with the library button on the form's title line (MCO-884, board C1). A search lists the
 * library's designs as text, and "Use this" fills the form from the one picked. A link pasted into
 * the search, or into Source, does the same, and Source needs no button.
 *
 * Text only, on purpose: a thumbnail would be the player's browser loading the library's images,
 * which is the traffic RedenMC pays for. The one image Seam takes is copied once, at the first save.
 */

const val DESIGN_SOURCE_RESULTS_ID = "design-source-results"
const val DESIGN_SOURCE_QUERY_ID = "design-source-query"

/** Where the search posts: the query is `q`. */
const val DESIGN_SOURCE_SEARCH_URL = "/designs/create/source/search"

/**
 * The library whose search the form shows, by its name (MCO-884). A hidden field of the form, so a
 * pick and a refused save draw the search again; on `/designs/create` it opens the search directly.
 */
const val DESIGN_LIBRARY_PARAM = "library"

/** Where the library button posts the form, to get it back with the library's search open. */
const val DESIGN_LIBRARY_OPEN_URL = "/designs/create/library"

const val DESIGN_LIBRARY_BUTTON_ID = "design-library-button"

/** What a pick or a pasted link sends the whole form with, so nothing typed so far is lost. */
private const val WHOLE_FORM = "#$DESIGN_FORM_ID form.idea-form"

/** What the form says after it was filled from a source, or after the source failed. */
sealed interface SourceNotice {
    /** [onlyBlanks]: an existing design only had its empty fields filled, so the author's answers stand. */
    data class Filled(val source: DesignSource, val designName: String, val pageUrl: String, val onlyBlanks: Boolean, val copiesImage: Boolean) : SourceNotice {
        // The name is the library's content (mc-web CLAUDE.md, secret-bearing types).
        override fun toString() = "Filled(source=${source.name}, designName=${redacted(designName)}, pageUrl=$pageUrl, onlyBlanks=$onlyBlanks, copiesImage=$copiesImage)"
    }

    /** The source could not be read. The link is kept, and everything else is the author's to fill. */
    data class Failed(val source: DesignSource) : SourceNotice
}

/**
 * The library button at the end of a new design's title line (MCO-884, boards C1 and C3). One
 * library is a button naming it; two or more are "From a library", the project menu's dropdown
 * (np-menu) with a door per library. Each posts the form as it stands and gets it back with that
 * library's search open and focused, so nothing typed is lost; the response also removes this.
 */
fun FlowContent.designLibraryButton(libraries: List<DesignSource> = DesignSources.all) {
    val only = libraries.singleOrNull()
    if (only != null) {
        button(classes = buttonClasses(ButtonVariant.SECONDARY, classes = "design-library-button")) {
            id = DESIGN_LIBRARY_BUTTON_ID
            type = ButtonType.button
            opensLibrary(only)
            libraryLogo(only, "design-library-button__logo")
            +"From ${only.name}"
        }
    } else if (libraries.isNotEmpty()) {
        details("np-menu") {
            id = DESIGN_LIBRARY_BUTTON_ID
            summary(buttonClasses(ButtonVariant.SECONDARY, classes = "np-menu__trigger design-library-button")) { +"From a library" }
            div("np-menu__panel") {
                div("np-menu__header") { sectionHeading("Libraries") }
                libraries.forEach { source ->
                    button(classes = "np-menu__door") {
                        type = ButtonType.button
                        opensLibrary(source)
                        libraryLogo(source, "design-library-button__logo")
                        span("np-menu__door-text") {
                            span("np-menu__door-title") { +source.name }
                        }
                    }
                }
            }
        }
    }
}

private fun HTMLTag.opensLibrary(source: DesignSource) {
    hxPost(DESIGN_LIBRARY_OPEN_URL)
    hxInclude(WHOLE_FORM)
    // A library's name is its adapter's own constant, so it needs no escaping in JSON.
    attributes["hx-vals"] = """{"$DESIGN_LIBRARY_PARAM":"${source.name}"}"""
    hxTarget("#$DESIGN_FORM_ID")
    hxSwap("outerHTML")
}

private fun FlowContent.libraryLogo(source: DesignSource, classes: String) {
    img(src = source.logoPath, classes = classes) {
        alt = ""
        attributes["width"] = "20"
        attributes["height"] = "20"
    }
}

/** [focus]: the player just asked for it, so the cursor goes in the box. */
fun FlowContent.designSourceSearch(source: DesignSource, focus: Boolean = false) {
    section("design-source-search") {
        div("design-source-search__head") {
            img(src = source.logoPath, classes = "design-source-credit__logo") {
                alt = ""
                attributes["width"] = "32"
                attributes["height"] = "32"
            }
            label("form-label design-source-search__label") {
                htmlFor = DESIGN_SOURCE_QUERY_ID
                +"Start from a design on ${source.name}"
            }
        }
        input(type = InputType.search, classes = "form-control") {
            id = DESIGN_SOURCE_QUERY_ID
            name = "q"
            placeholder = "Search ${source.name}, or paste a link to a design there"
            maxLength = "200"
            attributes["autocomplete"] = "off"
            // Arrows, Enter and Escape over the results (design-source-search.js).
            attributes["data-source-search"] = ""
            attributes["aria-controls"] = DESIGN_SOURCE_RESULTS_ID
            hxGet(DESIGN_SOURCE_SEARCH_URL)
            hxTrigger("input changed delay:400ms, search")
            hxTarget("#$DESIGN_SOURCE_RESULTS_ID")
            hxSwap("innerHTML")
            attributes["hx-sync"] = "this:replace"
            // Which library the search asks; a pasted link finds its own library whatever this says.
            attributes["hx-vals"] = """{"$SOURCE_NAME_PARAM":"${source.name}"}"""
            if (focus) attributes["autofocus"] = ""
        }
        p("form-help-text") {
            +"Seam fills in what ${source.name} knows. The file stays there, and the design links to it. "
            +"Materials and rates are still yours to add."
        }
        div("design-source-search__results") {
            id = DESIGN_SOURCE_RESULTS_ID
            attributes["aria-live"] = "polite"
        }
    }
}

/** The search's answer: the designs found, a sentence when there are none, or that the source failed. */
fun designSourceResults(source: DesignSource, hits: List<SourceHit>?, query: String): String = createHTML().div {
    when {
        hits == null -> p("form-help-text") {
            +"${source.name} didn't answer. Try again in a moment, or fill the design in by hand."
        }
        query.isBlank() -> {}
        hits.isEmpty() -> p("form-help-text") { +"Nothing on ${source.name} matches \"${query.take(100)}\"." }
        else -> ul("design-source-results") {
            hits.forEach { hit -> li("design-source-hit") { sourceHit(source, hit) } }
        }
    }
}

private fun FlowContent.sourceHit(source: DesignSource, hit: SourceHit) {
    div("design-source-hit__text") {
        span("design-source-hit__name") { +hit.name.ifBlank { hit.key } }
        val meta = listOfNotNull(
            hit.uploader?.let { "uploaded by $it" },
            hit.versions.takeIf { it.isNotEmpty() }?.let { versionsWords(it) },
            hit.downloads?.let { if (it == 1) "1 download" else "${formatPlainCount(it.toLong())} downloads" },
        )
        // One span per part, so a narrow line breaks between parts and never before a "·".
        if (meta.isNotEmpty()) span("design-source-hit__meta") {
            meta.forEachIndexed { i, part -> span("design-source-hit__part") { +(if (i == 0) part else "· $part") } }
        }
    }
    div("design-source-hit__actions") {
        a(href = source.pageUrl(hit.key), classes = "design-source-hit__view") {
            attributes["target"] = "_blank"
            attributes["rel"] = "noopener noreferrer"
            +"View on ${source.name}"
        }
        ghostButton(small = true) {
            type = ButtonType.button
            // What Enter presses on the result marked from the keyboard (design-source-search.js).
            attributes["data-source-use"] = ""
            hxPost(DESIGN_SOURCE_PICK_URL)
            hxInclude(WHOLE_FORM)
            // The key is held to [A-Za-z0-9_-] by the adapter, so it needs no escaping in JSON.
            attributes["hx-vals"] = """{"$SOURCE_NAME_PARAM":"${source.name}","$SOURCE_KEY_PARAM":"${hit.key}"}"""
            hxTarget("#$DESIGN_FORM_ID")
            hxSwap("outerHTML")
            +"Use this"
        }
    }
}

/** "1.17.x to 26.x", "1.20.x": the first and last a source lists, as it writes them. */
private fun versionsWords(versions: List<String>): String =
    if (versions.size == 1) versions.single() else "${versions.first()} to ${versions.last()}"

/** Where a pick on a new design posts. An existing design's form posts to its own `/edit/source`. */
const val DESIGN_SOURCE_PICK_URL = "/designs/create/source"

/** The form's own route plus `/source`: a pasted Source link fills the form the same way. */
fun sourceFillUrl(formAction: String): String = if (formAction == "/designs/create") DESIGN_SOURCE_PICK_URL else "$formAction/source"

/** Callout at the top of the form after a pick or a pasted link (MCO-845). */
internal fun FlowContent.sourceNotice(notice: SourceNotice) {
    when (notice) {
        is SourceNotice.Filled -> div("callout callout--info design-source-notice") {
            attributes["role"] = "status"
            div("callout__body") {
                span("callout__lead") { +"Filled in from ${notice.source.name}." }
                p {
                    +if (notice.onlyBlanks) "Only the fields that were empty took ${notice.source.name}'s answers. " else ""
                    +"Check \"${notice.designName}\", then add what it makes. "
                }
                // Where the materials come from, said where it is read first: Seam keeps no copy
                // of the file, so the player's own download is the only list there is.
                p {
                    +"For its materials, "
                    a(href = notice.pageUrl, classes = "design-source-notice__link") {
                        attributes["target"] = "_blank"
                        attributes["rel"] = "noopener noreferrer"
                        +"download the .litematic from ${notice.source.name}"
                    }
                    +" and drop it under Materials. Seam reads the list and doesn't keep the file"
                    +if (notice.copiesImage) ". The preview image is copied into Seam when you save." else "."
                }
            }
        }
        is SourceNotice.Failed -> div("callout callout--error design-source-notice") {
            attributes["role"] = "alert"
            div("callout__body") {
                span("callout__lead") { +"Couldn't read that design from ${notice.source.name}." }
                p { +"The link is kept as its Source. Fill in the rest by hand, or try again in a moment." }
            }
        }
    }
}

/** The preview image to copy at the first save, carried by the form until then. */
internal fun FlowContent.sourceImageField(url: String?) {
    if (url != null) hiddenInput(name = SOURCE_IMAGE_PARAM) { value = url }
}
