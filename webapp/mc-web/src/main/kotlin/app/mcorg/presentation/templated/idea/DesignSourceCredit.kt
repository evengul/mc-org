package app.mcorg.presentation.templated.idea

import app.mcorg.pipeline.idea.source.DesignSource
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.img
import kotlinx.html.p
import kotlinx.html.span

/**
 * The credit a library gets beside every link to it and every download that goes to it (MCO-845):
 * its logo, large enough to recognise, its name, and that the files are on a third-party site,
 * downloaded at the player's own risk. RedenMC asked for its name and logo near the link or the
 * action button, and for a disclaimer, because it does not mainly operate in Europe.
 *
 * The logo is Seam's own copy under /static: a design page never loads anything from the library.
 */
fun FlowContent.designSourceCredit(source: DesignSource, withRisk: Boolean = true) {
    div("design-source-credit") {
        img(src = source.logoPath, classes = "design-source-credit__logo") {
            // The name is written beside it, so the logo itself says nothing more to a screen reader.
            alt = ""
            attributes["width"] = "32"
            attributes["height"] = "32"
        }
        div("design-source-credit__text") {
            span("design-source-credit__name") { +"Hosted on ${source.name}" }
            // Said once per page: beside the download when the page has one (see IdeaPage's Source row).
            if (withRisk) p("design-source-credit__risk") {
                +"${source.name} is a third-party site. Seam hasn't checked its files, so download them at your own risk."
            }
        }
    }
}
