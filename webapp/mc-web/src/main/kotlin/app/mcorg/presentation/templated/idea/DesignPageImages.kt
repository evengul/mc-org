package app.mcorg.presentation.templated.idea

import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.storage.FileStorage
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
    val headpiece = images.firstOrNull() ?: return
    div("design-page__block design-page__block--headpiece") {
        designImage(headpiece, alt = "The design")
    }
}

/** The rest, in the owner's order, after the materials. A section set off by a rule, not a box. */
fun FlowContent.designGallery(images: List<DesignImage>) {
    val gallery = images.drop(1)
    if (gallery.isEmpty()) return
    section("design-page__block design-page__block--gallery design-gallery") {
        h2("design-gallery__title") { +"More images" }
        ul("design-gallery__list") {
            gallery.forEachIndexed { i, image ->
                li { designImage(image, alt = "Image ${i + 2} of the design", lazy = true) }
            }
        }
    }
}

private fun FlowContent.designImage(image: DesignImage, alt: String, lazy: Boolean = false) {
    img(classes = "design-image") {
        src = FileStorage.signedUrl(image.pageFileId)
        this.alt = alt
        // The stored size, so the page reserves the space before the bytes arrive.
        attributes["width"] = image.pageWidth.toString()
        attributes["height"] = image.pageHeight.toString()
        if (lazy) attributes["loading"] = "lazy"
    }
}
