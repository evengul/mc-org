package app.mcorg.pipeline.head

import com.github.tomakehurst.wiremock.client.WireMock
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Constructed skins for the head tests. Nothing here touches the network. */
object SkinFixtures {
    const val FACE = 0xFF336699.toInt()
    const val HAT = 0xFFCC3300.toInt()

    /** What a profile's active skin URL looks like once sign-in has recorded it. */
    const val SKIN_URL = "http://textures.minecraft.net/texture/abc123"

    /** A skin whose face is [FACE] and whose hat layer is [hat] (default: transparent). [unit] 1 is 64 wide. */
    fun skin(unit: Int = 1, height: Int = 64 * unit, hat: Int = 0x00000000): ByteArray {
        val image = BufferedImage(64 * unit, height, BufferedImage.TYPE_INT_ARGB)
        fill(image, 8 * unit, 8 * unit, 8 * unit, FACE)
        if (hat != 0) fill(image, 40 * unit, 8 * unit, 8 * unit, hat)
        return png(image)
    }

    fun fill(image: BufferedImage, x0: Int, y0: Int, size: Int, argb: Int) {
        for (y in y0 until y0 + size) for (x in x0 until x0 + size) image.setRGB(x, y, argb)
    }

    fun png(image: BufferedImage): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()

    /** Registers the texture download: the app fetches the path from the configured base, whatever host the URL names. */
    fun stubTexture(wireMock: WireMock, skin: ByteArray) {
        wireMock.register(
            WireMock.get("/texture/abc123")
                .willReturn(WireMock.aResponse().withStatus(200).withHeader("Content-Type", "image/png").withBody(skin))
        )
    }
}
