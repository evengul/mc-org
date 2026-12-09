package app.mcorg.presentation.templated.idea

import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.presentation.templated.files.reportFileLink
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.item.Experience
import app.mcorg.pipeline.idea.commonsteps.ItemFacts
import app.mcorg.presentation.templated.dsl.pages.ratePerHourText
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.figcaption
import kotlinx.html.figure
import kotlinx.html.h2
import kotlinx.html.h3
import kotlinx.html.id
import kotlinx.html.p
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

/**
 * The gallery images tied to one of [modes] (MCO-843), by way, in the ways' order. Only a design
 * with more than one way ties images to them; with one, every image is the gallery's. The headpiece
 * leads the whole design, so it is never one of a way's.
 */
internal fun wayImages(images: List<DesignImage>, modes: List<IdeaProductionMode>): Map<String, List<DesignImage>> {
    if (modes.size < 2) return emptyMap()
    val tied = images.drop(1).filter { it.wayName != null && it.pageUrl() != null }.groupBy { it.wayName!! }
    return modes.mapNotNull { mode -> tied[mode.name]?.let { mode.name to it } }.toMap()
}

/**
 * The gallery images tied to a way, under the way's name and what it makes and costs (MCO-843):
 * a post that shows one picture per way to build reads the same way here. After the materials,
 * before the shared gallery.
 */
fun FlowContent.designWayImages(images: List<DesignImage>, modes: List<IdeaProductionMode>, items: Map<String, ItemFacts>) {
    val byWay = wayImages(images, modes)
    if (byWay.isEmpty()) return
    // Numbered as the shared gallery numbers its images, among every offered one after the headpiece.
    val galleryNumber = images.drop(1).filter { it.pageUrl() != null }.withIndex().associate { (i, image) -> image.id to i + 2 }
    section("design-page__block design-page__block--ways design-gallery design-ways") {
        id = "design-ways"
        h2("design-gallery__title") { +"Each way" }
        modes.filter { it.name in byWay }.forEach { mode ->
            div("design-way") {
                h3("design-way__name") { +mode.name }
                wayFacts(mode, items)?.let { p("design-way__facts") { +it } }
                ul("design-gallery__list") {
                    byWay.getValue(mode.name).forEach { image ->
                        val url = image.pageUrl() ?: return@forEach
                        li { designImage(image, url, alt = "Image ${galleryNumber.getValue(image.id)} of the design", lazy = true) }
                    }
                }
            }
        }
    }
}

/** "Makes Wither Skeleton Skull 120/h, Coal 800/h · 51 materials · 2,778 items", or null when the way says neither. */
private fun wayFacts(mode: IdeaProductionMode, items: Map<String, ItemFacts>): String? {
    val makes = mode.rates.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int?>> { it.value ?: -1 }.thenBy { it.key })
        .map { (itemId, rate) ->
            val name = items[itemId]?.name?.let { itemDisplayName(itemId, it) } ?: itemDisplayName(itemId, null)
            val rateText = when {
                rate == null || rate <= 0 -> "rate unknown"
                Experience.isExperience(itemId) -> Experience.rateText(rate)
                else -> ratePerHourText(rate)
            }
            "$name $rateText"
        }
    val shown = makes.take(WAY_FACTS_ITEMS)
    val makesLine = if (shown.isEmpty()) null else {
        "Makes " + shown.joinToString(", ") + if (makes.size > shown.size) ", and ${makes.size - shown.size} more" else ""
    }
    val costs = mode.requirements.takeIf { mode.isBuildTime && it.isNotEmpty() }?.let { requirements ->
        materialCountLine(requirements.map { (id, q) -> MaterialRow(id, id, q.toLong()) })
    }
    return listOfNotNull(makesLine, costs).joinToString(" · ").ifEmpty { null }
}

/** How many of a way's items its line names before "and N more". */
private const val WAY_FACTS_ITEMS = 3

/**
 * The rest, in the owner's order, after the materials. A section set off by a rule, not a box.
 * Images tied to a way are shown with it instead ([designWayImages]).
 */
fun FlowContent.designGallery(images: List<DesignImage>, modes: List<IdeaProductionMode>) {
    val withWays = wayImages(images, modes).values.flatten().map { it.id }.toSet()
    val gallery = images.drop(1).mapNotNull { image -> image.pageUrl()?.let { image to it } }
    // Numbered among every offered gallery image, so an image keeps the alt it had before ways took some.
    val shown = gallery.withIndex().filter { (_, entry) -> entry.first.id !in withWays }
    if (shown.isEmpty()) return
    section("design-page__block design-page__block--gallery design-gallery") {
        h2("design-gallery__title") { +"More images" }
        ul("design-gallery__list") {
            shown.forEach { (i, entry) ->
                val (image, url) = entry
                li { designImage(image, url, alt = "Image ${i + 2} of the design", lazy = true) }
            }
        }
    }
}

/**
 * An offered image, and the report link every offered file sits beside (MCO-780). With a caption
 * (MCO-843) it is a figure: the caption under the image, and the image's alt. Without one it is
 * drawn exactly as before, [alt] and all.
 */
private fun FlowContent.designImage(image: DesignImage, url: String, alt: String, lazy: Boolean = false, focalY: Int? = null) {
    val caption = image.caption
    if (caption == null) {
        div("design-image__frame") { designImageContent(image, url, alt, lazy, focalY) }
    } else {
        figure("design-image__frame") {
            designImageContent(image, url, caption, lazy, focalY)
            figcaption("design-image__caption") { +caption }
        }
    }
}

private fun FlowContent.designImageContent(image: DesignImage, url: String, alt: String, lazy: Boolean, focalY: Int?) {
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

/** The `--focus-y` the headpiece's band reads (design-page.css, idea-wizard.css). */
fun focusStyle(focalY: Int): String = "--focus-y: ${focalY.coerceIn(0, 100)}%"
