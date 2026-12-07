package app.mcorg.pipeline.idea.images

import app.mcorg.storage.FileKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DesignImageScalerTest {

    private fun image(width: Int, height: Int, alpha: Boolean = false): BufferedImage {
        val image = BufferedImage(width, height, if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = if (alpha) Color(30, 120, 200, 128) else Color(30, 120, 200)
        g.fillRect(0, 0, width / 2, height)
        g.color = if (alpha) Color(200, 80, 20, 255) else Color(200, 80, 20)
        g.fillRect(width / 2, 0, width - width / 2, height)
        g.dispose()
        return image
    }

    private fun BufferedImage.bytes(format: String) =
        ByteArrayOutputStream().also { ImageIO.write(this, format, it) }.toByteArray()

    private fun scaled(bytes: ByteArray): ScaledImage =
        assertIs<DesignImageScaler.Outcome.Scaled>(DesignImageScaler.scale(bytes)).image

    private fun read(rendition: Rendition): BufferedImage = ImageIO.read(ByteArrayInputStream(rendition.bytes))

    @Test
    fun `a large screenshot is stored at the page edge and as a square card`() {
        val result = scaled(image(3200, 1800).bytes("png"))

        assertEquals(1600 to 900, result.page.width to result.page.height)
        assertEquals(176 to 176, result.card.width to result.card.height)
        // An opaque screenshot becomes JPEG, far smaller than the PNG it came in as.
        assertEquals("image/jpeg", result.page.contentType)
        assertEquals("image/jpeg", FileKind.IMAGE.detect(result.page.bytes))
        assertEquals(1600, read(result.page).width)
        assertEquals(176, read(result.card).width)
    }

    @Test
    fun `a portrait image fits the page edge on its long side`() {
        val result = scaled(image(1000, 4000).bytes("png"))
        assertEquals(400 to 1600, result.page.width to result.page.height)
        assertEquals(176 to 176, result.card.width to result.card.height)
    }

    @Test
    fun `an image smaller than both sizes is never enlarged`() {
        val result = scaled(image(120, 90).bytes("png"))
        assertEquals(120 to 90, result.page.width to result.page.height)
        assertEquals(90 to 90, result.card.width to result.card.height)
    }

    @Test
    fun `the card is cut from the middle`() {
        // Left half blue, right half orange: a centred square crop keeps both.
        val card = read(scaled(image(800, 200).bytes("png")).card)
        assertTrue(Color(card.getRGB(10, 88)).blue > 150, "left of the card is the blue half")
        assertTrue(Color(card.getRGB(165, 88)).red > 150, "right of the card is the orange half")
    }

    @Test
    fun `an image with transparency stays PNG`() {
        val result = scaled(image(400, 300, alpha = true).bytes("png"))
        assertEquals("image/png", result.page.contentType)
        assertEquals("image/png", result.card.contentType)
        assertTrue(read(result.page).colorModel.hasAlpha())
    }

    @Test
    fun `a JPEG is read`() {
        assertEquals(800, scaled(image(800, 600).bytes("jpeg")).page.width)
    }

    @ParameterizedTest
    @ValueSource(strings = ["lossy.webp", "lossy-alpha.webp", "lossless-alpha.webp"])
    fun `a WebP is read`(name: String) {
        val bytes = javaClass.getResourceAsStream("/images/$name")!!.readAllBytes()
        assertEquals("image/webp", FileKind.IMAGE.detect(bytes))
        val result = scaled(bytes)
        assertTrue(result.page.width > 0)
        assertEquals(result.card.width, result.card.height)
    }

    @Test
    fun `bytes that start like an image but are not one are unreadable`() {
        val png = image(100, 100).bytes("png")
        val truncated = png.copyOf(40)
        assertEquals(DesignImageScaler.Outcome.Unreadable, DesignImageScaler.scale(truncated))
    }

    @Test
    fun `an image that declares more pixels than the ceiling is refused before decoding`() {
        // A real PNG header claiming 20,000 x 20,000, with no pixel data behind it. Decoding it
        // would need 1.6 GB; reading the header costs nothing.
        assertEquals(DesignImageScaler.Outcome.TooManyPixels, DesignImageScaler.scale(pngHeader(20_000, 20_000)))
    }

    private fun pngHeader(width: Int, height: Int): ByteArray {
        val ihdr = ByteArrayOutputStream().apply {
            write("IHDR".toByteArray())
            write(int(width)); write(int(height))
            write(byteArrayOf(8, 2, 0, 0, 0)) // 8-bit RGB, no interlace
        }.toByteArray()
        val crc = CRC32().apply { update(ihdr) }.value.toInt()
        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            write(int(13)); write(ihdr); write(int(crc))
        }.toByteArray()
    }

    private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
}
