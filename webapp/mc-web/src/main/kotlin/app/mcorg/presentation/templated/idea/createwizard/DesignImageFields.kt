package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.pipeline.idea.images.DESIGN_IMAGE_FIELD
import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.images.MAX_IMAGE_CAPTION_LENGTH
import app.mcorg.pipeline.idea.images.imageCaptionField
import app.mcorg.pipeline.idea.images.imageWayField
import app.mcorg.pipeline.idea.images.MAX_DESIGN_IMAGES
import app.mcorg.presentation.OnSuccess
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.idea.focusStyle
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.HTMLTag
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.hr
import kotlinx.html.id
import kotlinx.html.img
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.tabIndex
import kotlinx.html.stream.createHTML
import kotlinx.html.ul

const val DESIGN_IMAGES_ID = "design-images"

/** The submit button's name and value that ask the save to come back to the image field. */
const val SAVE_THEN_PARAM = "then"
const val SAVE_THEN_IMAGES = "images"

/**
 * The Image field, first under "About it" (board F7), and the gallery under it (MCO-645).
 *
 * Every change here takes effect at once, through its own route, rather than with the form's Save:
 * an upload has to be stored to be shown, and a design that does not exist yet has nowhere to put
 * it, so a new design says images come after its first Save.
 *
 * Signed URLs: the caller has already passed the edit route's owner check, so the viewer is the
 * design's editor. A reported image is not shown even to them (MCO-780).
 *
 * The inputs sit inside the design's `<form>` and post multipart straight from themselves, never
 * from a nested form, which would close the outer one early (see `draftItemRequirementFields`).
 */
fun FlowContent.designImageFields(ideaId: Int?, images: List<DesignImage>, ways: List<String>) {
    div("design-images") {
        id = DESIGN_IMAGES_ID
        designImagesContent(ideaId, images, ways)
    }
}

/** The fields alone, for the image routes to answer with. */
fun designImageFieldsHtml(ideaId: Int, images: List<DesignImage>, ways: List<String>): String =
    createHTML().div("design-images") {
        id = DESIGN_IMAGES_ID
        designImagesContent(ideaId, images, ways)
    }

/**
 * [ways] are the design's stored ways. A gallery image can be tied to one only once there are two
 * (MCO-843): with one, there is nothing to tell apart.
 */
private fun FlowContent.designImagesContent(ideaId: Int?, images: List<DesignImage>, ways: List<String>) {
    if (ideaId == null) {
        div("form-group") {
            span("form-label") { +"Image" }
            // Saves the whole form and comes straight back here (owner, 2026-12-07), rather than
            // Save, then Edit, then find the field again. A save that is refused stays on the form
            // like any other.
            secondaryButton(classes = "design-images__save-first") {
                type = ButtonType.submit
                name = SAVE_THEN_PARAM
                value = SAVE_THEN_IMAGES
                +"Save and add images"
            }
            p("form-help-text") { +"An image is stored with the design, so it is saved first, then opened here again." }
        }
        return
    }
    headpieceField(ideaId, images.firstOrNull())
    if (images.isNotEmpty()) galleryField(ideaId, images.drop(1), atCap = images.size >= MAX_DESIGN_IMAGES, ways = ways.takeIf { it.size > 1 })
}

private fun FlowContent.headpieceField(ideaId: Int, headpiece: DesignImage?) {
    div("form-group") {
        span("form-label") { +"Image" }
        if (headpiece == null) {
            uploadButton(ideaId, "Add an image")
        } else {
            val url = headpiece.pageUrl()
            if (url == null) {
                hiddenNote()
            } else {
                focusSetter(ideaId, headpiece, url)
            }
            // The headpiece leads the whole design, so it takes a caption but no way.
            imageDetails(ideaId, headpiece, ways = null)
            div("design-images__actions") {
                uploadButton(ideaId, "Replace", replacing = headpiece.id)
                if (url != null && headpiece.focalY != null && headpiece.cutOnPhone()) imageAction(ideaId, headpiece.id, "focus", "Back to the middle")
                imageAction(ideaId, headpiece.id, "remove", "Remove")
            }
        }
        p("form-help-text") {
            +"Shown on the card and at the top of the design's page."
            if (headpiece != null && headpiece.pageUrl() != null && headpiece.cutOnPhone()) {
                +" A phone shows the bright part: drag it, or tap where it should go."
            }
        }
        fieldError(DESIGN_IMAGE_FIELD)
    }
}

private fun FlowContent.galleryField(ideaId: Int, gallery: List<DesignImage>, atCap: Boolean, ways: List<String>?) {
    hr("design-images__rule")
    div("form-group") {
        span("form-label") { +"More images" }
        if (gallery.isNotEmpty()) {
            ul("design-images__gallery") {
                gallery.forEachIndexed { i, image ->
                    li("design-images__item") {
                        val url = image.cardUrl()
                        if (url == null) {
                            span("design-images__thumb design-images__thumb--hidden") { +"Hidden" }
                        } else {
                            img(classes = "design-images__thumb") {
                                src = url
                                alt = image.caption ?: "Image ${i + 2}"
                                attributes["width"] = "88"
                                attributes["height"] = "88"
                            }
                        }
                        div("design-images__body") {
                            imageDetails(ideaId, image, ways)
                            div("design-images__actions") {
                                // Positions in the whole order: the headpiece is 0, this image is i + 1.
                                imageAction(ideaId, image.id, "place?index=0", "Use as headpiece")
                                if (i > 0) imageAction(ideaId, image.id, "place?index=$i", "Earlier")
                                if (i < gallery.lastIndex) imageAction(ideaId, image.id, "place?index=${i + 2}", "Later")
                                imageAction(ideaId, image.id, "remove", "Remove")
                            }
                        }
                    }
                }
            }
        }
        if (!atCap) uploadButton(ideaId, "Add another image")
        p("form-help-text") {
            +"A nether side, the inside, a redstone layer. Up to $MAX_DESIGN_IMAGES images in all."
            if (ways != null) +" An image tied to a way shows beside that way's rates and materials. A way added since the last Save is offered once it is saved."
        }
    }
}

/**
 * An image's caption and, when [ways] is not null, its way (MCO-843). Each saves on its own when it
 * changes, through the image's details route, sending only its own value: the fields sit inside the
 * design's form, whose other fields are the Save's business. The ids let htmx put focus back in the
 * field it was in once the image fields are drawn again.
 */
private fun FlowContent.imageDetails(ideaId: Int, image: DesignImage, ways: List<String>?) {
    val captionField = imageCaptionField(image.id)
    val wayField = imageWayField(image.id)
    div("design-images__details") {
        div("design-images__detail") {
            label("form-label design-images__detail-label") {
                htmlFor = captionField
                +"Caption"
            }
            input(type = InputType.text, classes = "form-control") {
                id = captionField
                name = captionField
                maxLength = MAX_IMAGE_CAPTION_LENGTH.toString()
                placeholder = "What it shows"
                image.caption?.let { value = it }
                detailsRequest(ideaId, image.id, captionField)
                // Enter saves the caption rather than the whole design (design-image-details.js).
                attributes["data-image-caption"] = ""
            }
        }
        if (ways != null) {
            div("design-images__detail") {
                label("form-label design-images__detail-label") {
                    htmlFor = wayField
                    +"Way"
                }
                select("form-control") {
                    id = wayField
                    name = wayField
                    detailsRequest(ideaId, image.id, wayField)
                    option {
                        value = ""
                        selected = image.wayName == null || image.wayName !in ways
                        +"All ways"
                    }
                    ways.forEach { way ->
                        option {
                            value = way
                            selected = image.wayName == way
                            +way
                        }
                    }
                }
            }
        }
        fieldError(captionField)
    }
}

private fun HTMLTag.detailsRequest(ideaId: Int, imageId: Int, field: String) {
    hxPost("/designs/$ideaId/images/$imageId/details")
    hxTrigger("change")
    attributes["hx-params"] = field
    hxTarget("#$DESIGN_IMAGES_ID")
    hxSwap("outerHTML")
}

/**
 * The phone's band, the 180 px window the design page shows a headpiece in, is a 358 x 180 box on a
 * 390 px phone (design-page.css). The form draws its window at that shape.
 */
private const val BAND_WIDTH = 358
private const val BAND_HEIGHT = 180

/**
 * The headpiece shown whole, with the phone's band drawn over it as a bright window that the owner
 * drags to the part to keep (MCO-782), and the card's square beside it, cut live the same way. What
 * the window frames is what a phone shows; `design-image-focus.js` moves it and saves where it stops.
 *
 * The window is placed the way the band is (`object-position: 50% <y>%`), so the stored value is
 * the same one the page and the card read. An image no taller than the band's shape is not cut on a
 * phone, so there is nothing to place, and it is shown plain.
 *
 * A vertical slider to assistive technology, since a place down the image is all it sets.
 */
private fun FlowContent.focusSetter(ideaId: Int, headpiece: DesignImage, url: String) {
    if (!headpiece.cutOnPhone()) {
        img(classes = "design-images__headpiece") {
            src = url
            alt = "The design's image"
            attributes["width"] = headpiece.pageWidth.toString()
            attributes["height"] = headpiece.pageHeight.toString()
        }
        return
    }
    div("design-images__setter") {
        headpiece.focalY?.let { attributes["style"] = focusStyle(it) }
        div("design-images__focus") {
            tabIndex = "0"
            attributes["role"] = "slider"
            attributes["aria-label"] = "Part of the image a phone shows"
            attributes["aria-orientation"] = "vertical"
            attributes["aria-valuemin"] = "0"
            attributes["aria-valuemax"] = "100"
            attributes["aria-valuenow"] = (headpiece.focalY ?: 50).toString()
            attributes["aria-valuetext"] = focusText(headpiece.focalY)
            attributes["data-focus-url"] = "/designs/$ideaId/images/${headpiece.id}/focus"
            img(classes = "design-images__headpiece") {
                src = url
                alt = "The design's image"
                attributes["width"] = headpiece.pageWidth.toString()
                attributes["height"] = headpiece.pageHeight.toString()
                attributes["draggable"] = "false"
            }
            span("design-images__window") { attributes["aria-hidden"] = "true" }
        }
        div("design-images__preview") {
            // The page size again, cut in the browser the way the card is cut on the server, so it
            // follows the window while it moves. The stored card is cut on save.
            img(classes = "design-images__card-preview") {
                src = url
                alt = ""
                attributes["width"] = "88"
                attributes["height"] = "88"
                attributes["draggable"] = "false"
            }
            span("design-images__preview-label") { +"Card" }
        }
    }
}

/** True when a phone's band cuts the image top and bottom, so there is a part to choose. */
private fun DesignImage.cutOnPhone(): Boolean = pageHeight.toLong() * BAND_WIDTH > pageWidth.toLong() * BAND_HEIGHT

/** What the slider says it is set to; design-image-focus.js says the same as it moves. */
private fun focusText(focalY: Int?): String = when (focalY) {
    null -> "The middle"
    0 -> "The top"
    100 -> "The bottom"
    else -> "$focalY% down"
}

/**
 * In place of an image someone reported (MCO-780). The owner can still remove or replace it; only
 * the operator can bring it back.
 */
private fun FlowContent.hiddenNote() {
    p("design-images__hidden") { +"Someone reported this image, so it is hidden until it is reviewed. You can replace or remove it." }
}

/**
 * A file input drawn as a button: the label is what is seen and clicked, the input inside it is
 * what is focused and what posts. Choosing a file sends it.
 */
private fun FlowContent.uploadButton(ideaId: Int, text: String, replacing: Int? = null) {
    label(buttonClasses(ButtonVariant.SECONDARY, classes = "design-images__upload")) {
        input(type = InputType.file, classes = "visually-hidden") {
            name = DESIGN_IMAGE_FIELD
            accept = "image/png,image/jpeg,image/webp"
            hxPost("/designs/$ideaId/images" + (replacing?.let { "?replace=$it" } ?: ""))
            attributes["hx-encoding"] = "multipart/form-data"
            hxTrigger("change")
            hxTarget("#$DESIGN_IMAGES_ID")
            hxSwap("outerHTML")
            // Emptied once sent, so choosing the same file again still fires a change.
            hxOnSuccess(OnSuccess.ClearValue)
        }
        +text
    }
}

private fun FlowContent.imageAction(ideaId: Int, imageId: Int, path: String, text: String) {
    ghostButton {
        type = ButtonType.button
        hxPost("/designs/$ideaId/images/$imageId/$path")
        hxTarget("#$DESIGN_IMAGES_ID")
        hxSwap("outerHTML")
        +text
    }
}
