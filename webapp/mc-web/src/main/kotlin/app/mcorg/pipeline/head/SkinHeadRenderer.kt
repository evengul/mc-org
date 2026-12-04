package app.mcorg.pipeline.head

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/**
 * Draws a player's head from their skin texture (MCO-722): the 8x8 face, the 8x8 hat layer over
 * it, scaled up with nearest-neighbour so the pixels stay square. Pure — bytes in, bytes out.
 *
 * Skins are 64x64 (or the legacy 64x32); an HD skin is a multiple of that, so every coordinate is
 * scaled by `width / 64`. The face is at (8, 8), the hat at (40, 8), both in 64-wide units.
 */
object SkinHeadRenderer {
    /** The output edge in pixels. Shown at 24 and 32 CSS px, so 2x the larger. */
    const val HEAD_SIZE = 64

    /** A real skin is a few KB; this bounds what we will hold and decode. */
    const val MAX_SKIN_BYTES = 256 * 1024
    private const val MAX_SKIN_EDGE = 1024

    /** @return the head as PNG bytes, or null when [skin] is not a skin we can read. */
    fun render(skin: ByteArray): ByteArray? {
        if (skin.isEmpty() || skin.size > MAX_SKIN_BYTES) return null
        val image = decode(skin) ?: return null
        val unit = image.width / 64
        if (unit < 1 || image.width % 64 != 0 || (image.height != image.width && image.height != image.width / 2)) return null

        val face = image.getSubimage(8 * unit, 8 * unit, 8 * unit, 8 * unit)
        val hat = image.getSubimage(40 * unit, 8 * unit, 8 * unit, 8 * unit)
        // A legacy skin often fills its whole overlay area with an opaque colour (classically black).
        // Minecraft ignores that area when it has no transparent pixel at all; so do we, or the head is a black square.
        val legacy = image.height == image.width / 2
        val hatShown = !legacy || hasTransparency(image, 32 * unit, 0, 32 * unit, 32 * unit)

        val out = BufferedImage(HEAD_SIZE, HEAD_SIZE, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until HEAD_SIZE) {
            for (x in 0 until HEAD_SIZE) {
                // Nearest neighbour: the centre sample of the source pixel this output pixel lies in.
                val sx = (x * 8 / HEAD_SIZE) * unit + unit / 2
                val sy = (y * 8 / HEAD_SIZE) * unit + unit / 2
                // The face has no use for a hole in it, so it is drawn opaque whatever its alpha says.
                val base = face.getRGB(sx, sy) or (0xFF shl 24)
                out.setRGB(x, y, if (hatShown) over(base, hat.getRGB(sx, sy)) else base)
            }
        }
        return ByteArrayOutputStream().use { bytes ->
            if (!ImageIO.write(out, "png", bytes)) return null
            bytes.toByteArray()
        }
    }

    private fun decode(skin: ByteArray): BufferedImage? = try {
        // In memory: ImageIO's default stream may spool to a cache file.
        MemoryCacheImageInputStream(ByteArrayInputStream(skin)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.input = input
                // Check the dimensions before allocating the raster.
                if (reader.getWidth(0) > MAX_SKIN_EDGE || reader.getHeight(0) > MAX_SKIN_EDGE) null
                else reader.read(0)
            } finally {
                reader.dispose()
            }
        }
    } catch (_: Exception) {
        null
    }

    /** Minecraft's rule for a legacy overlay: any pixel under half alpha means the area is drawn. */
    private fun hasTransparency(image: BufferedImage, x0: Int, y0: Int, w: Int, h: Int): Boolean {
        for (y in y0 until y0 + h) for (x in x0 until x0 + w) if ((image.getRGB(x, y) ushr 24) < 128) return true
        return false
    }

    /** [top] over [bottom], source-over, both non-premultiplied ARGB. */
    private fun over(bottom: Int, top: Int): Int {
        val ta = top ushr 24
        if (ta == 0) return bottom
        if (ta == 255) return top
        val inv = 255 - ta
        fun channel(shift: Int) = (((top shr shift) and 0xFF) * ta + ((bottom shr shift) and 0xFF) * inv) / 255
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
