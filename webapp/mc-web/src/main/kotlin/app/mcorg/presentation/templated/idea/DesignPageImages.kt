package app.mcorg.presentation.templated.idea

import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.presentation.templated.files.reportFileLink
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.h2
import kotlinx.html.img
import kotlinx.html.li
import kotlinx.html.section
import kotlinx.html.ul

/*
 * A design's images on its page (MCO-645). Both are drawn only from the design page route, which
 * IdeaVisibilityPlugin has already let this reader through, so signing the URLs here shows nothing
 * the reader may not see. A design with no image draws neither block, and the page closes up.
 *
 * Forked databases (a worktree, a preview) carry production's rows without its bytes: the image
 * then fails to load in a box that keeps its size, which file-storage.md accepts.
 */

/** The headpiece, under the heading: top of the main column on desktop, before the facts on a phone (board A3). */
fun FlowContent.designHeadpiece(images: List<DesignImage>) {
    // A reported headpiece is not swapped for the next image: the owner chose which picture leads.
    val headpiece = images.firstOrNull() ?: return
    val url = headpiece.pageUrl() ?: return
    div("design-page__block design-page__block--headpiece") {
        designImage(headpiece, url, alt = "The design", focalY = headpiece.focalY)
    }
}

/** The rest, in the owner's order, after the materials. A section set off by a rule, not a box. */
fun FlowContent.designGallery(images: List<DesignImage>) {
    val gallery = images.drop(1).mapNotNull { image -> image.pageUrl()?.let { image to it } }
    if (gallery.isEmpty()) return
    section("design-page__block design-page__block--gallery design-gallery") {
        h2("design-gallery__title") { +"More images" }
        ul("design-gallery__list") {
            gallery.forEachIndexed { i, (image, url) ->
                li { designImage(image, url, alt = "Image ${i + 2} of the design", lazy = true) }
            }
        }
    }
}

/** An offered image, and the report link every offered file sits beside (MCO-780). */
private fun FlowContent.designImage(image: DesignImage, url: String, alt: String, lazy: Boolean = false, focalY: Int? = null) {
    div("design-image__frame") {
        img(classes = "design-image") {
            src = url
            this.alt = alt
            // The stored size, so the page reserves the space before the bytes arrive.
            attributes["width"] = image.pageWidth.toString()
            attributes["height"] = image.pageHeight.toString()
            if (lazy) attributes["loading"] = "lazy"
            // Where the phone's band keeps the image in view (MCO-782), as a value for the
            // stylesheet to place, like a progress bar's width. Set only when the owner chose a
            // point, so an image without one is drawn exactly as before.
            focalY?.let { attributes["style"] = focusStyle(it) }
        }
        // The page size is the file reported; the card's thumbnail of it goes down with it
        // (DesignImage.offered).
        reportFileLink(image.page)
    }
}

/** The `--focus-y` the headpiece's band reads (design-page.css, idea-wizard.css). */
fun focusStyle(focalY: Int): String = "--focus-y: ${focalY.coerceIn(0, 100)}%"
