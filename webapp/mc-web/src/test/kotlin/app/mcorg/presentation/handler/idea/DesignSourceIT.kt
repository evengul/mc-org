package app.mcorg.presentation.handler.idea

import app.mcorg.config.AppConfig
import app.mcorg.config.RedenMcApiConfig
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.storage.FileStorage
import app.mcorg.storage.S3FileStore
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.storage.GarageContainer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * MCO-845 — a design added from RedenMC. The API is a fake fed with responses captured from
 * RedenMC; the image host is WireMock, through the real provider, so the Referer and the path
 * checks are the ones production makes.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@WireMockTest
class DesignSourceIT : WithUser() {
    private lateinit var info: WireMockRuntimeInfo
    private val originalStatic = AppConfig.redenMcStaticBaseUrl

    /** Every URL the fake RedenMC API was asked for. */
    private val calls = mutableListOf<String>()

    private val image = "https://static.redenmc.com/hashed/21fbd9a07cb5891efea7d8d44168b0f7.jpg"
    private val supremeRaid = "https://redenmc.com/litematica/supremeraid"

    @BeforeAll
    fun storage() = FileStorage.useForTests(S3FileStore(GarageContainer.config))

    @AfterAll
    fun storageBack() = FileStorage.useForTests(null)

    @BeforeEach
    fun point(info: WireMockRuntimeInfo) {
        this.info = info
        AppConfig.redenMcStaticBaseUrl = info.httpBaseUrl
        calls.clear()
        redenMcAnswers { url ->
            when {
                url.contains("/litematica/search") -> Result.success(fixture("search-iron-farm.json"))
                url.contains("/yisibite/supremeraid/") -> Result.success(fixture("info-not-original-heading.json"))
                url.contains("/yisibite/30f14d8b-fc42-447c-86f7-d852db330cff/") -> Result.success(fixture("info-original.json"))
                else -> Result.failure(AppFailure.ApiError.HttpError(404, null))
            }
        }
    }

    @AfterEach
    fun restore() {
        AppConfig.redenMcStaticBaseUrl = originalStatic
        RedenMcApiConfig.resetProvider()
    }

    private fun redenMcAnswers(answer: (String) -> Result<AppFailure.ApiError, String>) =
        RedenMcApiConfig.useFakeProvider { _: HttpMethod, url: String -> calls += url; answer(url) }

    private fun fixture(name: String) = javaClass.getResource("/redenmc/$name")!!.readText()

    // --- Opening a library (MCO-884) ------------------------------------------------------------

    private val searchBox = """id="design-source-query""""

    @Test
    fun `a new design's form has the library button and no search`() = testApplication {
        val client = app()
        val body = client.get("/designs/create") { addAuthCookie(this) }.bodyAsText()
        assertContains(body, """id="design-library-button"""")
        assertContains(body, ">From RedenMC<")
        assertFalse(body.contains(searchBox), "the search waits for the button")
        assertEquals(0, calls.size)
    }

    @Test
    fun `the button brings the form back with RedenMC's search focused, keeps what was typed, and removes itself`() = testApplication {
        val client = app()
        val response = client.submitForm(
            "/designs/create/library",
            form("library" to "RedenMC", "name" to "Typed", "itemRequirements[minecraft:hopper]" to "4"),
        ) { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, searchBox)
        assertContains(body, "Start from a design on RedenMC")
        assertTrue(Regex("""<input[^>]*id="design-source-query"[^>]*autofocus""").containsMatchIn(body), "the cursor goes in the search")
        assertContains(body, """value="Typed"""")
        assertContains(body, "minecraft:hopper")
        assertContains(body, """name="library" value="RedenMC"""")
        assertContains(body, """hx-target="#design-library-button" hx-swap="outerHTML"""")
        assertEquals(0, calls.size, "opening the search asks RedenMC nothing")
    }

    @Test
    fun `an unknown library changes nothing`() = testApplication {
        val client = app()
        val response = client.submitForm("/designs/create/library", form("library" to "Elsewhere")) { addAuthCookie(this); htmx() }
        assertEquals(HttpStatusCode.NoContent, response.status)
    }

    @Test
    fun `opening a library needs a signed-in player`() = testApplication {
        val client = app()
        val response = client.submitForm("/designs/create/library", form("library" to "RedenMC"))
        assertEquals(HttpStatusCode.Found, response.status)
    }

    @Test
    fun `a link to the form with a library opens on its search, without the button`() = testApplication {
        val client = app()
        val body = client.get("/designs/create?library=redenmc") { addAuthCookie(this) }.bodyAsText()
        assertContains(body, searchBox)
        assertFalse(body.contains("""id="design-library-button""""))
    }

    @Test
    fun `the search stays open through a pick and a refused save, and only takes the cursor when opened`() = testApplication {
        val client = app()
        val picked = client.submitForm(
            "/designs/create/source",
            form("sourceName" to "RedenMC", "sourceKey" to "supremeraid", "library" to "RedenMC"),
        ) { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(picked, searchBox)
        assertFalse(Regex("""<input[^>]*id="design-source-query"[^>]*autofocus""").containsMatchIn(picked))

        val refused = client.submitForm("/designs/create", form("name" to "", "library" to "RedenMC")) { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(refused, "Couldn't save.")
        assertContains(refused, searchBox)
    }

    @Test
    fun `a pasted RedenMC link fills a form with no search open, and opens none`() = testApplication {
        val client = app()
        val body = client.submitForm("/designs/create/source", form("source" to supremeRaid)) { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(body, """value="4.48M Supreme Raid Farm"""")
        assertFalse(body.contains(searchBox))
    }

    @Test
    fun `editing a design offers no library`() = testApplication {
        val client = app()
        val saved = client.submitForm("/designs/create", form("name" to "My raid farm", "category" to "FARM")) { addAuthCookie(this); htmx() }
        val id = designId(saved.headers["HX-Redirect"])
        val body = client.get("/designs/$id/edit") { addAuthCookie(this) }.bodyAsText()
        assertFalse(body.contains("""id="design-library-button""""))
        assertFalse(body.contains(searchBox))
    }

    // --- Picking -------------------------------------------------------------------------------

    @Test
    fun `picking a RedenMC design fills the form, with the link as Source and the file left there`() = testApplication {
        val client = app()
        val response = client.submitForm(
            "/designs/create/source",
            form("sourceName" to "RedenMC", "sourceKey" to "supremeraid", "name" to "", "itemRequirements[minecraft:hopper]" to "4"),
        ) { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Filled in from RedenMC.")
        assertContains(body, """value="4.48M Supreme Raid Farm"""")
        assertContains(body, """value="$supremeRaid"""")
        assertContains(body, "Hydrogen_PDC")
        assertContains(body, """value="Uploaded to RedenMC"""")
        assertContains(body, """value="Scorpio"""")
        assertContains(body, """name="sourceImage" value="$image"""")
        // Where the materials come from: the player's own download, dropped under Materials.
        assertContains(body, "download the .litematic from RedenMC")
        assertContains(body, """class="material-drop__source"""")
        assertContains(body, """href="$supremeRaid" class="material-drop__source-link"""")
        // The materials the player had already listed stay.
        assertContains(body, "minecraft:hopper")
        assertTrue(Regex("""name="filesAtSource" value="on" checked""").containsMatchIn(body), "the file stays at RedenMC")
        assertEquals(1, calls.size)
    }

    @Test
    fun `an unknown key leaves the form as posted and editable, with the link kept`() = testApplication {
        val client = app()
        val response = client.submitForm(
            "/designs/create/source",
            // The image an earlier pick left in the form.
            form("sourceName" to "RedenMC", "sourceKey" to "gone", "name" to "My own farm", "sourceImage" to image),
        ) { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertFalse(body.contains("name=\"sourceImage\""), "an earlier pick's image must not go to this design")
        assertContains(body, "Couldn't read that design from RedenMC.")
        assertContains(body, """value="My own farm"""")
        assertContains(body, """value="https://redenmc.com/litematica/gone"""")
        assertContains(body, "idea-form__save")
    }

    @Test
    fun `a RedenMC error leaves the form editable too`() = testApplication {
        val client = app()
        redenMcAnswers { Result.failure(AppFailure.ApiError.TimeoutError) }
        val body = client.submitForm(
            "/designs/create/source",
            form("source" to supremeRaid, "name" to "Typed"),
        ) { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(body, "Couldn't read that design from RedenMC.")
        assertContains(body, """value="Typed"""")
        assertContains(body, """value="$supremeRaid"""")
    }

    @Test
    fun `a pasted RedenMC link fills the form, and any other link changes nothing`() = testApplication {
        val client = app()
        val filled = client.submitForm("/designs/create/source", form("source" to supremeRaid)) { addAuthCookie(this); htmx() }
        assertContains(filled.bodyAsText(), """value="4.48M Supreme Raid Farm"""")

        val other = client.submitForm("/designs/create/source", form("source" to "https://discord.com/channels/1/2/3")) { addAuthCookie(this); htmx() }
        assertEquals(HttpStatusCode.NoContent, other.status)
        assertEquals(1, calls.size, "an ordinary link calls nobody")
    }

    @Test
    fun `a picked key that is not a RedenMC key changes nothing and calls nobody`() = testApplication {
        val client = app()
        val response = client.submitForm(
            "/designs/create/source",
            form("sourceName" to "RedenMC", "sourceKey" to "a b\"/../x"),
        ) { addAuthCookie(this); htmx() }
        assertEquals(HttpStatusCode.NoContent, response.status)
        assertEquals(0, calls.size)
    }

    @Test
    fun `filling the form needs a signed-in player`() = testApplication {
        val client = app()
        val response = client.submitForm("/designs/create/source", form("source" to supremeRaid))
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals(0, calls.size)
    }

    // --- Searching -----------------------------------------------------------------------------

    @Test
    fun `a search lists RedenMC's designs as text, without its images`() = testApplication {
        val client = app()
        val body = client.get("/designs/create/source/search?q=iron%20farm") { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(body, "Lag Efficient Tileable Bone Meal Farm (Chromoss)")
        assertContains(body, "View on RedenMC")
        // "Use this" names the design by its key (hx-vals, HTML-escaped in the attribute).
        assertContains(body, "sourceKey&quot;:&quot;10e32a32-aea5-4a2f-a43c-6484fc659442")
        assertFalse(body.contains("static.redenmc.com"), "the player's browser never loads RedenMC's images")
    }

    @Test
    fun `a search RedenMC fails says so`() = testApplication {
        val client = app()
        redenMcAnswers { Result.failure(AppFailure.ApiError.HttpError(502, null)) }
        val body = client.get("/designs/create/source/search?q=iron") { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(body, "RedenMC didn't answer.")
    }

    // --- Saving --------------------------------------------------------------------------------

    @Test
    fun `the first save copies the preview image once, with the whitelisted Referer, and keeps no file`() = testApplication {
        val client = app()
        info.wireMock.register(
            get(urlPathEqualTo("/hashed/21fbd9a07cb5891efea7d8d44168b0f7.jpg"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "image/png").withBody(png()))
        )
        val saved = client.submitForm(
            "/designs/create",
            form("name" to "Supreme raid", "category" to "FARM", "source" to supremeRaid, "sourceImage" to image),
        ) { addAuthCookie(this); htmx() }
        val id = designId(saved.headers["HX-Redirect"])

        assertEquals(1, runBlocking { GetDesignImagesStep.process(id).getOrThrow() }.size)
        info.wireMock.verifyThat(1, getRequestedFor(urlPathEqualTo("/hashed/21fbd9a07cb5891efea7d8d44168b0f7.jpg")).withHeader("Referer", equalTo("https://app.seam.gg/")))
        // The box was not ticked, and the design still keeps the file at RedenMC.
        assertTrue(filesAtSource(id))

        // A later save carries the image again only if the form was filled again; even then it adds none.
        client.submitForm(
            "/designs/$id/edit",
            form("name" to "Supreme raid", "category" to "FARM", "source" to supremeRaid, "sourceImage" to image),
        ) { addAuthCookie(this); htmx() }
        assertEquals(1, runBlocking { GetDesignImagesStep.process(id).getOrThrow() }.size)
    }

    @Test
    fun `an image URL that is not a RedenMC preview is never fetched`() = testApplication {
        val client = app()
        info.wireMock.register(get(urlPathMatching("/.*")).willReturn(aResponse().withStatus(200).withBody(png())))
        val saved = client.submitForm(
            "/designs/create",
            form(
                "name" to "Forged", "category" to "FARM", "source" to supremeRaid,
                "sourceImage" to "https://static.redenmc.com/minemev/30f14d8b-fc42-447c-86f7-d852db330cff/farm.litematic",
            ),
        ) { addAuthCookie(this); htmx() }
        val id = designId(saved.headers["HX-Redirect"])
        assertEquals(0, runBlocking { GetDesignImagesStep.process(id).getOrThrow() }.size)
        assertEquals(0, info.wireMock.serveEvents.size)
    }

    @Test
    fun `a pasted link on an existing design only fills what is empty`() = testApplication {
        val client = app()
        val saved = client.submitForm("/designs/create", form("name" to "My raid farm", "category" to "FARM")) { addAuthCookie(this); htmx() }
        val id = designId(saved.headers["HX-Redirect"])

        val body = client.submitForm(
            "/designs/$id/edit/source",
            form("name" to "My raid farm", "category" to "FARM", "source" to supremeRaid),
        ) { addAuthCookie(this); htmx() }.bodyAsText()
        assertContains(body, "Only the fields that were empty")
        assertContains(body, """value="My raid farm"""")
        assertFalse(body.contains("""value="4.48M Supreme Raid Farm""""))
        assertContains(body, """value="Uploaded to RedenMC"""")
    }

    @Test
    fun `the design page credits RedenMC and never calls it`() = testApplication {
        val client = app()
        val saved = client.submitForm(
            "/designs/create",
            form("name" to "Supreme raid", "category" to "FARM", "source" to supremeRaid),
        ) { addAuthCookie(this); htmx() }
        val id = designId(saved.headers["HX-Redirect"])
        calls.clear()

        val page = client.get("/designs/$id") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, "/static/images/sources/redenmc.png")
        assertContains(page, "Hosted on RedenMC")
        assertContains(page, "RedenMC is a third-party site.")
        assertContains(page, "Download it there")
        assertEquals(0, calls.size)
        assertEquals(0, info.wireMock.serveEvents.size)
    }

    // --- Helpers -------------------------------------------------------------------------------

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }

    private fun HttpRequestBuilder.htmx() = header("HX-Request", "true")

    private fun form(vararg pairs: Pair<String, String>): Parameters =
        ParametersBuilder().apply { pairs.forEach { (k, v) -> append(k, v) } }.build()

    private fun designId(redirect: String?): Int = assertNotNull(redirect, "the save redirects to the design").removePrefix("/designs/").toInt()

    private fun png(): ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()

    private fun filesAtSource(id: Int): Boolean = runBlocking {
        DatabaseSteps.query<Int, Boolean>(
            SafeSQL.select("SELECT files_at_source FROM ideas WHERE id = ?"),
            parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) },
        ).process(id).getOrThrow()
    }
}
