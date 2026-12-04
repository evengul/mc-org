package app.mcorg.pipeline.head

import app.mcorg.config.AppConfig
import app.mcorg.pipeline.Result
import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** The texture download and the render, with WireMock standing in for textures.minecraft.net. */
@WireMockTest
class FetchSkinHeadStepTest {
    private lateinit var wireMock: WireMock
    private val originalTextures = AppConfig.mojangTexturesBaseUrl

    @BeforeEach
    fun setup(info: WireMockRuntimeInfo) {
        wireMock = info.wireMock
        AppConfig.mojangTexturesBaseUrl = info.httpBaseUrl
    }

    @AfterEach
    fun restore() {
        AppConfig.mojangTexturesBaseUrl = originalTextures
    }

    private fun fetch(url: String = SkinFixtures.SKIN_URL) = runBlocking { FetchSkinHeadStep.process(url) }

    @Test
    fun `a skin url becomes a head`() {
        SkinFixtures.stubTexture(wireMock, SkinFixtures.skin())
        val result = fetch()
        assertIs<Result.Success<ByteArray>>(result)
        assert(result.value.isNotEmpty())
    }

    @Test
    fun `the download goes to the configured host, with the path from the url`() {
        SkinFixtures.stubTexture(wireMock, SkinFixtures.skin())
        fetch()
        wireMock.verifyThat(1, WireMock.getRequestedFor(WireMock.urlEqualTo("/texture/abc123")))
    }

    @Test
    fun `a stored url on any other host is refused and nothing is fetched`() {
        SkinFixtures.stubTexture(wireMock, SkinFixtures.skin())
        for (url in listOf(
            "http://evil.example/texture/abc123",
            "https://textures.minecraft.net.evil.example/texture/abc123",
            "http://textures.minecraft.net@evil.example/texture/abc123",
            "http://169.254.169.254/texture/abc123",
            "http://localhost:1234/texture/abc123",
            "file:///etc/passwd",
            "http://textures.minecraft.net:8080/texture/abc123",
            "http://textures.minecraft.net/../admin",
            "http://textures.minecraft.net/other/abc123",
            "",
        )) {
            assertIs<Result.Failure<*>>(fetch(url), url)
        }
        assertEquals(0, wireMock.find(WireMock.anyRequestedFor(WireMock.anyUrl())).size)
    }

    @Test
    fun `both schemes of the texture host are accepted`() {
        assertEquals("/texture/abc123", FetchSkinHeadStep.texturePathOf("http://textures.minecraft.net/texture/abc123"))
        assertEquals("/texture/abc123", FetchSkinHeadStep.texturePathOf("https://textures.minecraft.net/texture/abc123"))
        assertNull(FetchSkinHeadStep.texturePathOf("ftp://textures.minecraft.net/texture/abc123"))
    }

    @Test
    fun `a texture download that fails is no head`() {
        wireMock.register(WireMock.get("/texture/abc123").willReturn(WireMock.aResponse().withStatus(404)))
        assertIs<Result.Failure<*>>(fetch())
    }

    @Test
    fun `a texture that is not a skin is no head`() {
        SkinFixtures.stubTexture(wireMock, "not a png".toByteArray())
        assertIs<Result.Failure<*>>(fetch())
    }

    @Test
    fun `a redirect is no head and the target is never asked`() {
        wireMock.register(
            WireMock.get("/texture/abc123").willReturn(WireMock.aResponse().withStatus(302).withHeader("Location", "/texture/elsewhere"))
        )
        wireMock.register(
            WireMock.get("/texture/elsewhere")
                .willReturn(WireMock.aResponse().withStatus(200).withBody(SkinFixtures.skin()))
        )

        assertIs<Result.Failure<*>>(fetch())
        wireMock.verifyThat(0, WireMock.getRequestedFor(WireMock.urlEqualTo("/texture/elsewhere")))
    }

    @Test
    fun `a body far over the limit is no head`() {
        wireMock.register(
            WireMock.get("/texture/abc123")
                .willReturn(WireMock.aResponse().withStatus(200).withHeader("Content-Type", "image/png").withBody(ByteArray(10 * 1024 * 1024)))
        )
        assertIs<Result.Failure<*>>(fetch())
    }
}
