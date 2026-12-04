package app.mcorg.pipeline.head

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SkinHeadRendererTest {

    private fun render(skin: ByteArray): BufferedImage {
        val head = assertNotNull(SkinHeadRenderer.render(skin), "expected a head")
        return ImageIO.read(ByteArrayInputStream(head))
    }

    @Test
    fun `the head is the face scaled to a square`() {
        val head = render(SkinFixtures.skin())
        assertEquals(SkinHeadRenderer.HEAD_SIZE, head.width)
        assertEquals(SkinHeadRenderer.HEAD_SIZE, head.height)
        assertEquals(SkinFixtures.FACE, head.getRGB(0, 0))
        assertEquals(SkinFixtures.FACE, head.getRGB(63, 63))
    }

    @Test
    fun `scaling is nearest neighbour so a source pixel stays one crisp block`() {
        val skin = java.awt.image.BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        SkinFixtures.fill(skin, 8, 8, 8, SkinFixtures.FACE)
        skin.setRGB(9, 8, 0xFFFFFFFF.toInt()) // the second face pixel on the top row
        val head = render(SkinFixtures.png(skin))
        // 64 / 8 = 8 output pixels per source pixel: x 8..15 is the white one, with no blending at its edges.
        assertEquals(SkinFixtures.FACE, head.getRGB(7, 0))
        assertEquals(0xFFFFFFFF.toInt(), head.getRGB(8, 0))
        assertEquals(0xFFFFFFFF.toInt(), head.getRGB(15, 7))
        assertEquals(SkinFixtures.FACE, head.getRGB(16, 0))
        assertEquals(SkinFixtures.FACE, head.getRGB(8, 8))
    }

    @Test
    fun `an opaque hat pixel covers the face`() {
        val head = render(SkinFixtures.skin(hat = SkinFixtures.HAT))
        assertEquals(SkinFixtures.HAT, head.getRGB(30, 30))
    }

    @Test
    fun `a transparent hat layer leaves the face showing`() {
        val skin = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        SkinFixtures.fill(skin, 8, 8, 8, SkinFixtures.FACE)
        SkinFixtures.fill(skin, 40, 8, 8, SkinFixtures.HAT)
        // Cut one hat pixel back to fully transparent: the face shows through exactly there.
        skin.setRGB(40, 8, 0x00000000)
        val head = render(SkinFixtures.png(skin))
        assertEquals(SkinFixtures.FACE, head.getRGB(0, 0))
        assertEquals(SkinFixtures.HAT, head.getRGB(8, 0))
    }

    @Test
    fun `a half transparent hat pixel blends over the face`() {
        val head = render(SkinFixtures.skin(hat = 0x80FFFFFF.toInt()))
        val pixel = head.getRGB(0, 0)
        assertEquals(0xFF, pixel ushr 24, "the head itself is opaque")
        val red = (pixel shr 16) and 0xFF
        // Between the face's red (0x33) and white.
        assert(red in 0x90..0xA0) { "red was $red" }
    }

    @Test
    fun `a face with transparent pixels is drawn opaque`() {
        val skin = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        SkinFixtures.fill(skin, 8, 8, 8, 0x00336699)
        assertEquals(0xFF, render(SkinFixtures.png(skin)).getRGB(0, 0) ushr 24)
    }

    @Test
    fun `the legacy 64 by 32 layout works`() {
        val head = render(SkinFixtures.skin(height = 32, hat = SkinFixtures.HAT))
        assertEquals(SkinFixtures.HAT, head.getRGB(30, 30))
    }

    @Test
    fun `a legacy skin whose whole overlay area is opaque shows the face, as Minecraft does`() {
        val skin = BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB)
        SkinFixtures.fill(skin, 8, 8, 8, SkinFixtures.FACE)
        for (y in 0 until 32) for (x in 32 until 64) skin.setRGB(x, y, 0xFF000000.toInt())
        assertEquals(SkinFixtures.FACE, render(SkinFixtures.png(skin)).getRGB(30, 30))
    }

    @Test
    fun `a modern skin with an opaque overlay area still draws the hat`() {
        val skin = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        SkinFixtures.fill(skin, 8, 8, 8, SkinFixtures.FACE)
        for (y in 0 until 32) for (x in 32 until 64) skin.setRGB(x, y, SkinFixtures.HAT)
        assertEquals(SkinFixtures.HAT, render(SkinFixtures.png(skin)).getRGB(30, 30))
    }

    @Test
    fun `an HD skin is cropped at the scaled coordinates`() {
        val head = render(SkinFixtures.skin(unit = 2))
        assertEquals(SkinHeadRenderer.HEAD_SIZE, head.width)
        assertEquals(SkinFixtures.FACE, head.getRGB(40, 40))
    }

    @Test
    fun `things that are not skins give no head`() {
        assertNull(SkinHeadRenderer.render(ByteArray(0)))
        assertNull(SkinHeadRenderer.render("not a png".toByteArray()))
        assertNull(SkinHeadRenderer.render(SkinFixtures.png(BufferedImage(60, 60, BufferedImage.TYPE_INT_ARGB))))
        assertNull(SkinHeadRenderer.render(ByteArray(SkinHeadRenderer.MAX_SKIN_BYTES + 1)))
    }

    @Test
    fun `a skin wider than the limit is refused although it is a small file and a valid skin shape`() {
        // 2048 x 2048 of one colour compresses to a few KB, so the byte limit does not catch it and
        // the shape (a multiple of 64, square) is fine: only the dimension check stops it.
        val big = SkinFixtures.png(BufferedImage(2048, 2048, BufferedImage.TYPE_INT_ARGB))
        assert(big.size < SkinHeadRenderer.MAX_SKIN_BYTES) { "fixture must pass the byte limit, was ${big.size}" }

        assertNull(SkinHeadRenderer.render(big))
    }
}
