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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    // --- The focal point (MCO-782) -------------------------------------------------------------

    /**
     * A 200 x 1000 portrait in five 200 px bands, top to bottom: red, yellow, green, cyan, blue.
     * Its card is a 200 px square, so a cut always holds exactly one band when it is placed right.
     */
    private fun banded(): ByteArray {
        val image = BufferedImage(200, 1000, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        listOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE).forEachIndexed { i, color ->
            g.color = color
            g.fillRect(0, i * 200, 200, 200)
        }
        g.dispose()
        return image.bytes("png")
    }

    /** The colour [down] the card's height, rounded to the band it came from (JPEG moves it a little). */
    private fun bandAt(card: Rendition, down: Double): Color {
        val rgb = Color(read(card).getRGB(card.width / 2, (card.height * down).toInt()))
        return listOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE).minBy { band ->
            val dr = band.red - rgb.red; val dg = band.green - rgb.green; val db = band.blue - rgb.blue
            dr * dr + dg * dg + db * db
        }
    }

    private fun middleOf(card: Rendition): Color = bandAt(card, 0.5)

    private fun recut(bytes: ByteArray, focalY: Int?): Rendition =
        assertNotNull(DesignImageScaler.recutCard(bytes, focalY))

    @Test
    fun `an upload's card is cut from the middle`() {
        assertEquals(Color.GREEN, middleOf(scaled(banded()).card))
    }

    @Test
    fun `a card cut again with no focal point keeps the middle, as the upload did`() {
        assertEquals(Color.GREEN, middleOf(recut(banded(), null)))
    }

    @Test
    fun `a focal point at the top or the bottom cuts the card from that edge`() {
        assertEquals(Color.RED, middleOf(recut(banded(), 0)))
        assertEquals(Color.BLUE, middleOf(recut(banded(), 100)))
    }

    @Test
    fun `a focal point places the card's cut the way object-position places the page's band`() {
        // object-position 25% lines the image's 25% line up with the square's 25% line: the cut
        // starts at 25% of the 800 px to spare, row 200, and holds the yellow band edge to edge.
        // Centring the square on the 25% line instead would cut rows 150-350, red at the top.
        val quarter = recut(banded(), 25)
        assertEquals(Color.YELLOW to Color.YELLOW, bandAt(quarter, 0.1) to bandAt(quarter, 0.9))
        // And at 75%, rows 600-800, all cyan; centred, rows 650-850, blue at the bottom.
        val threeQuarters = recut(banded(), 75)
        assertEquals(Color.CYAN to Color.CYAN, bandAt(threeQuarters, 0.1) to bandAt(threeQuarters, 0.9))
    }

    @Test
    fun `a card cut again is a card`() {
        val card = recut(scaled(image(1000, 4000).bytes("png")).page.bytes, 80)
        assertEquals(176 to 176, card.width to card.height)
        assertEquals("image/jpeg", card.contentType)
    }

    @Test
    fun `page bytes that cannot be read give no card`() {
        assertNull(DesignImageScaler.recutCard(banded().copyOf(40), 50))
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
