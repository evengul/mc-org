package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.images.AddDesignImageStep
import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import app.mcorg.pipeline.idea.images.imageCaptionField
import app.mcorg.pipeline.idea.images.imageWayField
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.storage.FileStorage
import app.mcorg.storage.S3FileStore
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.storage.GarageContainer
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-843 — a design image's caption and way: saved through the image's details route, shown under
 * the image and as its alt, and an image tied to a way shown with that way. The ways are rewritten
 * on every Save, so the link has to survive a Save that keeps the way and let go when the way goes.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignImageCaptionIT : WithUser() {

    private lateinit var stranger: TokenProfile

    @BeforeAll
    fun setUp() {
        FileStorage.useForTests(S3FileStore(GarageContainer.config))
        stranger = createExtraUser()
        seedItem("1.21.4", "minecraft:wither_skeleton_skull", "Wither Skeleton Skull")
        seedItem("1.21.4", "minecraft:coal", "Coal")
    }

    @AfterAll
    fun tearDown() {
        FileStorage.useForTests(null)
    }

    // --- Captions -------------------------------------------------------------------------------

    @Test
    fun `a caption shows under its image and is its alt, escaped as text`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = false)
        val (headpiece, gallery) = List(2) { addImage(design) }

        assertEquals(HttpStatusCode.OK, client.details(design, headpiece, caption = "Kill chamber").status)
        assertEquals(HttpStatusCode.OK, client.details(design, gallery, caption = "  <b>Overworld</b> bridge  ").status)

        assertEquals(listOf("Kill chamber", "<b>Overworld</b> bridge"), images(design).map { it.caption })
        val page = client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, """alt="Kill chamber"""")
        assertContains(page, """<figcaption class="design-image__caption">Kill chamber</figcaption>""")
        assertContains(page, "&lt;b&gt;Overworld&lt;/b&gt; bridge")
        assertFalse("<b>Overworld</b>" in page, "the caption was written as HTML")
    }

    @Test
    fun `an image with no caption reads as it did before`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = false)
        repeat(2) { addImage(design) }

        val page = client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, """alt="The design"""")
        assertContains(page, """alt="Image 2 of the design"""")
        assertFalse("<figcaption" in page)
    }

    @Test
    fun `a blank caption clears it, and one past the limit is refused`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = false)
        val image = addImage(design)
        client.details(design, image, caption = "Kill chamber")

        val tooLong = client.details(design, image, caption = "x".repeat(61))
        assertEquals(HttpStatusCode.UnprocessableEntity, tooLong.status)
        assertEquals("Kill chamber", images(design).single().caption)

        assertEquals(HttpStatusCode.OK, client.details(design, image, caption = "   ").status)
        assertNull(images(design).single().caption)
    }

    @Test
    fun `someone else cannot caption an image of a design they can see`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = false)
        val image = addImage(design)
        makePublic(design)

        val response = client.details(design, image, caption = "Mine now", as_ = stranger)
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertNull(images(design).single().caption)
    }

    // --- Ways -----------------------------------------------------------------------------------

    @Test
    fun `an image tied to a way shows with that way, and the rest stay in the shared gallery`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = true)
        val (_, cheap, skirt, bridge) = List(4) { addImage(design) }
        client.details(design, cheap, caption = "Cheap variant", way = "Cheap variant")
        client.details(design, skirt, caption = "Skirt variant", way = "Skirt variant")
        client.details(design, bridge, caption = "Overworld bridge")

        val page = client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText()
        val ways = page.substringAfter("""id="design-ways"""").substringBefore("</section>")
        val gallery = page.substringAfter("More images").substringBefore("</section>")
        assertContains(ways, "Cheap variant")
        assertContains(ways, "Makes Wither Skeleton Skull 120 / hour")
        assertContains(ways, idOf(design, cheap).toString())
        assertContains(ways, idOf(design, skirt).toString())
        assertFalse(idOf(design, bridge).toString() in ways)
        assertContains(gallery, idOf(design, bridge).toString())
        assertFalse(idOf(design, cheap).toString() in gallery)
    }

    @Test
    fun `the form offers a way only on gallery images of a design with more than one way`() = testApplication {
        val client = app()
        val oneWay = saveDesign(client, twoWays = false)
        val (_, plain) = List(2) { addImage(oneWay) }
        val twoWays = saveDesign(client, twoWays = true)
        val (headpiece, gallery) = List(2) { addImage(twoWays) }

        val oneForm = client.get("/designs/$oneWay/edit") { addAuthCookie(this) }.bodyAsText()
        assertFalse("name=\"${imageWayField(plain)}\"" in oneForm)
        val twoForm = client.get("/designs/$twoWays/edit") { addAuthCookie(this) }.bodyAsText()
        assertContains(twoForm, "name=\"${imageWayField(gallery)}\"")
        assertContains(twoForm, ">All ways</option>")
        assertFalse("name=\"${imageWayField(headpiece)}\"" in twoForm)
        assertContains(twoForm, "name=\"${imageCaptionField(headpiece)}\"")
    }

    @Test
    fun `a way the design does not have is refused, and so is any way on a design with one`() = testApplication {
        val client = app()
        val twoWays = saveDesign(client, twoWays = true)
        val (_, image) = List(2) { addImage(twoWays) }
        val oneWay = saveDesign(client, twoWays = false)
        val (_, lone) = List(2) { addImage(oneWay) }

        assertEquals(HttpStatusCode.NotFound, client.details(twoWays, image, way = "Gold variant").status)
        assertEquals(HttpStatusCode.NotFound, client.details(oneWay, lone, way = "Default").status)
        assertNull(images(twoWays)[1].wayName)
        assertNull(images(oneWay)[1].wayName)
    }

    @Test
    fun `saving the form keeps an image on its way, and removing the way returns it to All ways`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = true)
        val (_, cheap, skirt) = List(3) { addImage(design) }
        client.details(design, cheap, way = "Cheap variant")
        client.details(design, skirt, way = "Skirt variant")

        // The ways are deleted and written again on every Save; the images stay on theirs.
        saveDesign(client, twoWays = true, editing = design)
        assertEquals(listOf(null, "Cheap variant", "Skirt variant"), images(design).map { it.wayName })

        // The skirt variant renamed: its image lets go, the cheap variant's keeps its way.
        saveDesign(client, twoWays = true, editing = design, secondWay = "Gold variant")
        assertEquals(listOf(null, "Cheap variant", null), images(design).map { it.wayName })

        // Saved without a second way: down to one, so nothing is left to tell apart.
        saveDesign(client, twoWays = false, editing = design)
        assertEquals(listOf(null, null, null), images(design).map { it.wayName })
        // The pictures themselves are never deleted with a way.
        assertEquals(3, images(design).size)
    }

    @Test
    fun `replacing an image keeps its caption and its way`() = testApplication {
        val client = app()
        val design = saveDesign(client, twoWays = true)
        val (_, cheap) = List(2) { addImage(design) }
        client.details(design, cheap, caption = "Cheap variant", way = "Cheap variant")

        val replaced = client.post("/designs/$design/images?replace=$cheap") {
            addAuthCookie(this)
            setBody(MultiPartFormDataContent(formData {
                append("image", png(), Headers.build {
                    append(HttpHeaders.ContentDisposition, "form-data; name=\"image\"; filename=\"shot.png\"")
                    append(HttpHeaders.ContentType, "image/png")
                })
            }))
        }

        assertEquals(HttpStatusCode.OK, replaced.status)
        val after = images(design)[1]
        assertTrue(after.id != cheap)
        assertEquals("Cheap variant" to "Cheap variant", after.caption to after.wayName)
    }

    // --- Helpers --------------------------------------------------------------------------------

    private suspend fun HttpClient.details(
        design: Int,
        image: Int,
        caption: String? = null,
        way: String? = null,
        as_: TokenProfile = user,
    ): HttpResponse = submitForm(
        "/designs/$design/images/$image/details",
        ParametersBuilder().apply {
            caption?.let { append(imageCaptionField(image), it) }
            way?.let { append(imageWayField(image), it) }
        }.build(),
    ) {
        addAuthCookie(this, as_)
        header("HX-Request", "true")
    }

    /**
     * Saves a wither skeleton farm through the real form, built two ways or one, and returns its id.
     * With [editing], the same design is saved again through its edit route.
     */
    private suspend fun saveDesign(
        client: HttpClient,
        twoWays: Boolean,
        editing: Int? = null,
        secondWay: String = "Skirt variant",
    ): Int {
        val form = ParametersBuilder().apply {
            append("name", "Wither skeleton farm")
            append("category", "FARM")
            append("productionMode[0][kind]", "RUNTIME")
            append("productionMode[0][name]", if (twoWays) "Cheap variant" else "")
            append("productionRate[0][minecraft:wither_skeleton_skull]", "120")
            if (twoWays) {
                append("productionMode[1][kind]", "RUNTIME")
                append("productionMode[1][name]", secondWay)
                append("productionRate[1][minecraft:coal]", "800")
            }
        }.build()
        val saved = client.submitForm(editing?.let { "/designs/$it/edit" } ?: "/designs/create", form) {
            addAuthCookie(this)
            header("HX-Request", "true")
        }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        return editing ?: saved.headers["HX-Redirect"]!!.removePrefix("/designs/").toInt()
    }

    private fun addImage(design: Int): Int = runBlocking {
        when (val added = AddDesignImageStep(design, user.id).process(png())) {
            is Result.Success -> added.value
            is Result.Failure -> fail("could not add an image: ${added.error}")
        }
    }

    /** The image's page file id, which every signed URL for it contains. */
    private fun idOf(design: Int, image: Int) = images(design).single { it.id == image }.pageFileId

    private fun images(design: Int): List<DesignImage> = runBlocking { GetDesignImagesStep.process(design).getOrThrow() }

    private fun makePublic(design: Int) = runBlocking {
        DatabaseSteps.update<Int>(
            SafeSQL.update("UPDATE ideas SET visibility = 'PUBLIC' WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setInt(1, id) },
        ).process(design)
    }

    private fun png(): ByteArray {
        val image = BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color(90, 140, 60)
        g.fillRect(0, 0, 400, 300)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    /** Rates are checked against the catalog, which a database test starts without. */
    private fun seedItem(version: String, itemId: String, name: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING"),
            parameterSetter = { stmt, _ -> stmt.setString(1, version) }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed version $version: ${it.error}") }
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name) VALUES (?, ?, ?) " +
                    "ON CONFLICT (version, item_id) DO NOTHING"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, version)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
            }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed $itemId: ${it.error}") }
    }

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }
}
