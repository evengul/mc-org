package app.mcorg.presentation.handler.profile

import app.mcorg.config.AppConfig
import app.mcorg.domain.model.user.MinecraftProfile
import app.mcorg.pipeline.head.RecordSkinUrlStep
import app.mcorg.pipeline.head.SkinFixtures
import app.mcorg.presentation.handler.ProfileHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** MCO-722: the head served from our own origin, the texture host played by WireMock. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
@WireMockTest
class PlayerHeadRouteIT : WithUser() {
    private lateinit var info: WireMockRuntimeInfo
    private val originalTextures = AppConfig.mojangTexturesBaseUrl

    @BeforeEach
    fun point(info: WireMockRuntimeInfo) {
        this.info = info
        AppConfig.mojangTexturesBaseUrl = info.httpBaseUrl
    }

    @AfterEach
    fun restore() {
        AppConfig.mojangTexturesBaseUrl = originalTextures
    }

    private fun playerWithSkin(skin: String? = SkinFixtures.SKIN_URL) = createExtraUser().also {
        runBlocking { RecordSkinUrlStep.process(MinecraftProfile(it.uuid, it.minecraftUsername, skinUrl = skin)) }
    }

    @Test
    fun `the head image is a png from our own origin`() = testApplication {
        val client = setup()
        val player = playerWithSkin()
        SkinFixtures.stubTexture(info.wireMock, SkinFixtures.skin(hat = SkinFixtures.HAT))

        val response = client.get("/profile/head.png") { addAuthCookie(this, player) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Image.PNG, ContentType.parse(response.headers[HttpHeaders.ContentType]!!).withoutParameters())
        assertContains(response.headers[HttpHeaders.CacheControl]!!, "max-age=86400")
        val image = ImageIO.read(ByteArrayInputStream(response.bodyAsBytes()))
        assertEquals(64, image.width)
        assertEquals(SkinFixtures.HAT, image.getRGB(30, 30))
    }

    @Test
    fun `the slot gets an img that points at our own route`() = testApplication {
        val client = setup()
        val player = playerWithSkin()
        SkinFixtures.stubTexture(info.wireMock, SkinFixtures.skin())

        val response = client.get("/profile/head") { addAuthCookie(this, player) }
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(body, "src=\"/profile/head.png?v=")
        val cache = response.headers[HttpHeaders.CacheControl]!!
        assertContains(cache, "max-age=3600")
        assertContains(cache, "private")
        assertFalse(body.contains("textures.minecraft.net"), body)
    }

    @Test
    fun `a player who signed in with no skin gets no image from either route and nothing is fetched`() = testApplication {
        val client = setup()
        val player = playerWithSkin(skin = null)

        val slot = client.get("/profile/head") { addAuthCookie(this, player) }
        val image = client.get("/profile/head.png") { addAuthCookie(this, player) }

        assertEquals(HttpStatusCode.NoContent, slot.status)
        assertEquals("no-cache", slot.headers[HttpHeaders.CacheControl], "a 204 must not be cached: a head may exist a moment later")
        assertEquals(HttpStatusCode.NotFound, image.status)
        assertTrue(info.wireMock.find(com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor(com.github.tomakehurst.wiremock.client.WireMock.anyUrl())).isEmpty())
    }

    @Test
    fun `a skin that cannot be downloaded gives no image`() = testApplication {
        val client = setup()
        val player = playerWithSkin()
        info.wireMock.register(
            com.github.tomakehurst.wiremock.client.WireMock.get("/texture/abc123")
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(404))
        )

        assertEquals(HttpStatusCode.NoContent, client.get("/profile/head") { addAuthCookie(this, player) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/profile/head.png") { addAuthCookie(this, player) }.status)
    }

    @Test
    fun `a signed-out request gets neither route`() = testApplication {
        val client = setup()

        val slot = client.get("/profile/head")
        val image = client.get("/profile/head.png")

        assertNotEquals(HttpStatusCode.OK, slot.status)
        assertNotEquals(HttpStatusCode.OK, image.status)
        assertTrue(info.wireMock.find(com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor(com.github.tomakehurst.wiremock.client.WireMock.anyUrl())).isEmpty(), "no outbound call for a stranger")
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        routing {
            install(AuthPlugin)
            with(ProfileHandler()) {
                profileRoutes()
            }
        }
        return createClient { followRedirects = false }
    }
}
