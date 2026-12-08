package app.mcorg.pipeline.idea.images

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where image scaling runs: one image at a time, across the whole app, never on the call thread.
 *
 * Production has one CPU and one call thread (MCO-602). Scaling a large screenshot is a few hundred
 * milliseconds of CPU and holds a decoded raster, so two uploads at once would neither finish sooner
 * nor fit the heap better. Limited to one, it also always leaves `Default` a thread for the event
 * bus and the planner.
 */
val ImageScalingDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1, "seam-image-scaling")

/** One stored size of an image: re-encoded bytes and what they are. */
class Rendition(val bytes: ByteArray, val contentType: String, val width: Int, val height: Int)

/** The two sizes a design image is stored in. */
class ScaledImage(val page: Rendition, val card: Rendition)

/**
 * Scales an uploaded design image (MCO-645) to the two sizes Seam shows it at, so a phone
 * screenshot never reaches a card viewer at full size. The original is not kept.
 *
 * Sizes come from the design boards (MCO-743):
 * - **Page:** the image fills the content column, 343 CSS px on a phone and about 940 on desktop,
 *   180 px tall on the phone. [PAGE_EDGE] on the long side covers the desktop column at 1.7x.
 * - **Card:** an 88 CSS px square thumbnail beside the card's text. Stored as a [CARD_EDGE] square,
 *   2x, centre-cropped, so the card's `object-fit: cover` has nothing to throw away.
 *
 * Output is JPEG, or PNG when the image has transparency. The input type was already checked from
 * the bytes by `FileKind.IMAGE` before this runs; reading WebP needs the TwelveMonkeys plugin,
 * which registers itself with ImageIO.
 *
 * Pure, and blocking: callers run it on [ImageScalingDispatcher].
 */
object DesignImageScaler {
    const val PAGE_EDGE = 1600
    const val CARD_EDGE = 176

    /**
     * The most pixels an upload may declare. A 5 MB PNG can claim 20,000 x 20,000, which is 1.6 GB
     * decoded against a 768 MB heap; the dimensions are read from the header and checked before
     * any pixel is decoded. 50 megapixels is above any screenshot or phone camera in use.
     */
    const val MAX_PIXELS = 50_000_000L

    private const val JPEG_QUALITY = 0.85f

    sealed interface Outcome {
        data class Scaled(val image: ScaledImage) : Outcome
        /** No reader could decode the bytes, though their signature said image. */
        data object Unreadable : Outcome
        data object TooManyPixels : Outcome
    }

    fun scale(bytes: ByteArray): Outcome {
        val source = when (val decoded = decode(bytes)) {
            is Decoded.Image -> decoded.image
            Decoded.TooManyPixels -> return Outcome.TooManyPixels
            Decoded.Unreadable -> return Outcome.Unreadable
        }
        val alpha = source.colorModel.hasAlpha()

        val pageSize = fit(source.width, source.height, PAGE_EDGE)
        val page = resize(source, pageSize.first, pageSize.second, alpha)
        val card = card(source, focalY = null, alpha)

        return Outcome.Scaled(ScaledImage(page = encode(page, alpha), card = encode(card, alpha)))
    }

    /**
     * The card cut again from the stored page size [pageBytes], keeping [focalY] in view (MCO-782).
     * The page size is the largest copy Seam keeps, and at [PAGE_EDGE] its short side is far above
     * [CARD_EDGE]. Null when the bytes cannot be read.
     */
    fun recutCard(pageBytes: ByteArray, focalY: Int?): Rendition? {
        val source = (decode(pageBytes) as? Decoded.Image)?.image ?: return null
        val alpha = source.colorModel.hasAlpha()
        return encode(card(source, focalY, alpha), alpha)
    }

    /**
     * Covers a square: the short side scaled to [CARD_EDGE], the long side cut. Across, the middle
     * is kept. Down, [focalY] places the cut the way CSS `object-position: 50% <focalY>%` places
     * the page's band (the image's focalY% line on the square's focalY% line), so the card and the
     * page keep the same part in view. Null keeps the middle, as before the point existed.
     */
    private fun card(source: BufferedImage, focalY: Int?, alpha: Boolean): BufferedImage {
        val shortSide = min(source.width, source.height)
        val spare = source.height - shortSide
        val top = if (focalY == null) spare / 2 else (spare * focalY.coerceIn(0, 100) / 100.0).roundToInt()
        val cropped = source.getSubimage((source.width - shortSide) / 2, top, shortSide, shortSide)
        val cardEdge = min(CARD_EDGE, shortSide)
        return resize(cropped, cardEdge, cardEdge, alpha)
    }

    private sealed interface Decoded {
        class Image(val image: BufferedImage) : Decoded
        data object TooManyPixels : Decoded
        data object Unreadable : Decoded
    }

    private fun decode(bytes: ByteArray): Decoded = try {
        // In memory: ImageIO's default stream may spool to a cache file.
        MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return Decoded.Unreadable
            try {
                reader.input = input
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                if (width <= 0 || height <= 0) return Decoded.Unreadable
                if (width.toLong() * height > MAX_PIXELS) return Decoded.TooManyPixels

                // Decode no more pixels than the larger rendition needs: a 6000 px photo is read
                // at every other pixel, so the raster held is a quarter of the full one.
                val param = reader.defaultReadParam
                val step = max(1, min(max(width, height) / PAGE_EDGE, min(width, height) / CARD_EDGE))
                if (step > 1) param.setSourceSubsampling(step, step, 0, 0)
                Decoded.Image(reader.read(0, param))
            } finally {
                reader.dispose()
            }
        }
    } catch (_: Exception) {
        // A truncated or malformed file throws from deep inside the decoder; to the uploader it
        // is the same as any other image Seam cannot read.
        Decoded.Unreadable
    }

    /** The size [width] x [height] takes to fit inside [edge] x [edge], never enlarged. */
    private fun fit(width: Int, height: Int, edge: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        if (longSide <= edge) return width to height
        val ratio = edge.toDouble() / longSide
        return max(1, (width * ratio).roundToInt()) to max(1, (height * ratio).roundToInt())
    }

    /**
     * Downscales in halving steps, then once more to the exact size. One bilinear step from a
     * large source skips most of its pixels and aliases; halving keeps every pixel in play.
     */
    private fun resize(source: BufferedImage, width: Int, height: Int, alpha: Boolean): BufferedImage {
        val type = if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
        var current = source
        var w = source.width
        var h = source.height
        do {
            w = if (w / 2 >= width) w / 2 else width
            h = if (h / 2 >= height) h / 2 else height
            val next = BufferedImage(w, h, type)
            val g = next.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                g.drawImage(current, 0, 0, w, h, null)
            } finally {
                g.dispose()
            }
            current = next
        } while (w != width || h != height)
        return current
    }

    private fun encode(image: BufferedImage, alpha: Boolean): Rendition {
        val out = ByteArrayOutputStream()
        if (alpha) {
            check(ImageIO.write(image, "png", out)) { "no PNG writer" }
            return Rendition(out.toByteArray(), "image/png", image.width, image.height)
        }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(out).use { stream ->
                writer.output = stream
                val param = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = JPEG_QUALITY
                }
                writer.write(null, IIOImage(image, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return Rendition(out.toByteArray(), "image/jpeg", image.width, image.height)
    }
}
