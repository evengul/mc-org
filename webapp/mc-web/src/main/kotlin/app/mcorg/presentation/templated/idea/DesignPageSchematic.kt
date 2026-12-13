package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.idea.Idea
import app.mcorg.pipeline.idea.schematics.DesignSchematic
import app.mcorg.pipeline.idea.schematics.DesignSchematics
import app.mcorg.pipeline.idea.source.DesignSources
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.files.reportFileLink
import kotlinx.html.A
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.classes
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.span
import kotlinx.html.ul

/*
 * The Schematic block of a design's page (MCO-455): the slot MCO-644 left between Import and
 * Reference. Drawn only from the design page route, which IdeaVisibilityPlugin has already let this
 * reader through, so a download is offered exactly to whoever may see the design: its owner, a
 * world it is shared with, and anyone, signed out included, once it is shared with everyone.
 *
 * Beside every file go its credit and where it came from, and the report link every offered file
 * carries (MCO-780). A reported or removed file is no download, only its name and a sentence.
 * Forked databases (a worktree, a preview) carry production's rows without its bytes: the link is
 * drawn and the download fails, which file-storage.md accepts.
 */
fun FlowContent.designSchematic(idea: Idea, schematics: DesignSchematics) {
    val source = schematics.sourceUrl
    val atSource = schematics.offeredAtSource
    if (schematics.files.isEmpty() && !atSource) return
    section("design-page__block design-page__block--schematic design-schematic") {
        sectionHeading("Schematic", classes = "design-page__heading")
        val library = DesignSources.forUrl(source)
        if (atSource && source != null && library != null) {
            // A library hosts it (MCO-845): the download is on its page, where the author earns from it.
            p("design-schematic__elsewhere") {
                +"The .litematic is on ${library.name}. "
                externalLink(source) { +"Download it there" }
            }
            designSourceCredit(library)
        } else if (atSource && source != null) {
            // The maker offers it behind a link of their own: Seam keeps the link, never the file.
            p("design-schematic__elsewhere") {
                +"The maker offers the .litematic on their own page. "
                externalLink(source) { +"Get it there" }
            }
        } else {
            ul("design-schematic__list") {
                schematics.files.forEach { li("design-schematic__file") { schematicFile(it) } }
            }
        }
        p("design-schematic__credit") {
            +schematicCredit(idea)
            // The library's own credit already links it, just above.
            if (source != null && !(atSource && library != null)) {
                +" · "
                externalLink(source) {
                    +when {
                        atSource -> "from the maker's page"
                        else -> "from the original post"
                    }
                }
            }
        }
    }
}

/** The facts list's Source row (MCO-455): the post the design came from, as a short link. */
fun FlowContent.designSourceLink(sourceUrl: String) {
    externalLink(sourceUrl) {
        classes = setOf("design-facts__source")
        +sourceUrl.removePrefix("https://").removePrefix("http://").removePrefix("www.")
    }
}

/**
 * Under the Source link when its post also offers a world download (MCO-838). Seam links to it and
 * never hosts it, because it can't vouch for what a .zip holds; the second line says so, plainly.
 */
fun FlowContent.designWorldDownloadNote(withRisk: Boolean = true) {
    span("design-facts__world-download") { +"World download at the source" }
    if (withRisk) p("design-facts__world-download-risk") {
        +"Seam hasn't checked the files at the source. Download them at your own risk."
    }
}

private fun FlowContent.schematicFile(schematic: DesignSchematic) {
    val url = schematic.downloadUrl()
    if (url == null) {
        span("design-schematic__removed") { +"${schematic.name} was taken down." }
        return
    }
    a(href = url, classes = "design-schematic__download") {
        attributes["rel"] = "nofollow"
        +schematic.name
    }
    schematic.variant?.let { span("design-schematic__variant") { +it } }
    reportFileLink(schematic.file)
}

/** "by Mossbottom", "Author unknown", or, before anyone answered "Who made it", that it is not credited yet. */
internal fun schematicCredit(idea: Idea): String =
    idea.author?.creditAtLineStart() ?: "Not credited yet"

private fun FlowContent.externalLink(url: String, text: A.() -> Unit) {
    // Saved only once it parsed as an http(s) URL (designFilesFailures), so it is never a script URL.
    a(href = url) {
        attributes["rel"] = "noopener noreferrer nofollow"
        attributes["target"] = "_blank"
        text()
    }
}
