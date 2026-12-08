package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.images.AddDesignImageStep
import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.images.GetDesignImagesStep
import app.mcorg.pipeline.idea.images.MAX_DESIGN_IMAGES
import app.mcorg.pipeline.idea.images.SetDesignImageFocusStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.storage.FileStorage
import app.mcorg.storage.FileStore
import app.mcorg.storage.GetStoredFileStep
import app.mcorg.storage.S3FileStore
import app.mcorg.storage.StoredFile
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.storage.GarageContainer
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-645 — a design's images: added, ordered and removed by its editor through the real router,
 * stored in Garage at two scaled sizes, and shown only to whoever may see the design.
 *
 * What a private design's image must never do is reach someone else's HTML: the signed URL is the
 * only key to the bytes, so a page that renders it has shown the image. The visibility tests assert
 * on the stored file's object key, which every signed URL for it contains, not on an `<img>` tag.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignImagesIT : WithUser() {

    private val store: FileStore = S3FileStore(GarageContainer.config)
    private val tag = UUID.randomUUID().toString().take(8)
    private lateinit var stranger: TokenProfile

    @BeforeAll
    fun setUp() {
        FileStorage.useForTests(store)
        stranger = createExtraUser()
    }

    @AfterAll
    fun tearDown() {
        FileStorage.useForTests(null)
    }

    // --- Adding ---------------------------------------------------------------------------------

    @Test
    fun `the editor adds an image, stored scaled at a page size and a card size`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        val response = app().upload(design, png(3000, 2000))

        assertEquals(HttpStatusCode.OK, response.status)
        val image = images(design).single()
        assertContains(response.bodyAsText(), image.pageFileId.toString())
        assertEquals(1600 to 1067, image.pageWidth to image.pageHeight)

        val page = stored(image.pageFileId)
        val card = stored(image.cardFileId)
        // An opaque screenshot is stored as JPEG at its scaled size, never as the upload.
        assertEquals("image/jpeg", page.contentType)
        assertEquals(1600, decode(image.pageFileId).width)
        assertEquals(176 to 176, decode(image.cardFileId).let { it.width to it.height })
        assertEquals(user.id, card.ownerId)
    }

    @Test
    fun `the first image is the headpiece and later ones join the gallery in order`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        val client = app()
        repeat(3) { assertEquals(HttpStatusCode.OK, client.upload(design, png(200, 100)).status) }

        assertEquals(listOf(0, 1, 2), images(design).map { it.position })
    }

    @Test
    fun `bytes that are not an image are refused and nothing is stored`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        val response = app().upload(design, "not an image at all".toByteArray())

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "not an image Seam can show")
        assertTrue(images(design).isEmpty())
    }

    @Test
    fun `a design stops taking images at the cap`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        repeat(MAX_DESIGN_IMAGES) { addImage(design) }

        val response = app().upload(design, png(100, 100))

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "A design can have $MAX_DESIGN_IMAGES images")
        assertEquals(MAX_DESIGN_IMAGES, images(design).size)
    }

    @Test
    fun `someone else cannot add an image to a design they can see`() = testApplication {
        val design = createDesign(IdeaVisibility.PUBLIC)
        val response = app().upload(design, png(100, 100), as_ = stranger)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(images(design).isEmpty())
    }

    @Test
    fun `nobody signed out can add an image`() = testApplication {
        val design = createDesign(IdeaVisibility.PUBLIC)
        val response = app().upload(design, png(100, 100), as_ = null)

        assertTrue(response.status.value in 300..499, "a visitor's upload was answered ${response.status}")
        assertTrue(images(design).isEmpty())
    }

    // --- Ordering, replacing, removing ----------------------------------------------------------

    @Test
    fun `a gallery image can be made the headpiece`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        val first = addImage(design)
        addImage(design)
        val third = addImage(design)

        val response = app().post("/designs/$design/images/$third/place?index=0") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(third, first), images(design).map { it.id }.take(2))
    }

    @Test
    fun `removing an image deletes both of its stored files`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addImage(design)
        val image = images(design).single()

        val response = app().post("/designs/$design/images/${image.id}/remove") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(images(design).isEmpty())
        assertGone(image.pageFileId)
        assertGone(image.cardFileId)
    }

    @Test
    fun `replacing the headpiece puts the new image first and deletes the old one`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addImage(design)
        addImage(design)
        val (old, second) = images(design)

        val response = app().upload(design, png(300, 300), query = "?replace=${old.id}")

        assertEquals(HttpStatusCode.OK, response.status)
        val after = images(design)
        assertEquals(2, after.size)
        assertEquals(second.id, after[1].id)
        assertFalse(after.any { it.id == old.id })
        assertGone(old.pageFileId)
    }

    @Test
    fun `a full design can still have its headpiece replaced`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        repeat(MAX_DESIGN_IMAGES) { addImage(design) }
        val old = images(design).first()

        val response = app().upload(design, png(300, 300), query = "?replace=${old.id}")

        assertEquals(HttpStatusCode.OK, response.status)
        val after = images(design)
        assertEquals(MAX_DESIGN_IMAGES, after.size)
        assertFalse(after.any { it.id == old.id })
        assertEquals(300 to 300, after.first().pageWidth to after.first().pageHeight)
    }

    @Test
    fun `replacing an image that is no longer there adds nothing`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addImage(design)

        val response = app().upload(design, png(300, 300), query = "?replace=999999")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(1, images(design).size)
    }

    @Test
    fun `an image id from another design finds nothing`() = testApplication {
        val mine = createDesign(IdeaVisibility.PRIVATE)
        val other = createDesign(IdeaVisibility.PRIVATE)
        val image = addImage(other)

        val response = app().post("/designs/$mine/images/$image/remove") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(1, images(other).size)
    }

    @Test
    fun `deleting a design deletes its image files`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addImage(design)
        val image = images(design).single()

        val response = app().delete("/designs/$design") { addAuthCookie(this) }

        assertTrue(response.status.isSuccess(), "delete answered ${response.status}")
        assertGone(image.pageFileId)
        assertGone(image.cardFileId)
    }

    // --- The focal point (MCO-782) -------------------------------------------------------------

    @Test
    fun `setting the focal point cuts the card again from that part and the page band keeps it`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val before = images(design).single()
        assertEquals(Color.GREEN, middleOfCard(before.cardFileId), "an upload's card is cut from the middle")
        val client = app()

        val response = client.post("/designs/$design/images/${before.id}/focus?y=100") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val after = images(design).single()
        assertEquals(100, after.focalY)
        assertEquals(before.pageFileId, after.pageFileId, "the page size is kept; only the card is cut again")
        // A new file, so its URL is new and no browser shows the old crop from its cache.
        assertTrue(after.cardFileId != before.cardFileId)
        assertEquals(Color.BLUE, middleOfCard(after.cardFileId))
        assertGone(before.cardFileId)
        assertEquals(user.id, stored(after.cardFileId).ownerId)

        assertContains(response.bodyAsText(), "--focus-y: 100%")
        val page = client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, "--focus-y: 100%")
        val list = client.get("/designs?query=$tag") { addAuthCookie(this) }.bodyAsText()
        assertContains(list, StoredFile.keyFor(after.cardFileId))
    }

    @Test
    fun `an old card storage will not delete leaves the change made, not refused`() {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val image = images(design).single()
        val outage = object : FileStore by store {
            override suspend fun delete(key: String) = error("storage is down")
        }

        val result = runBlocking {
            SetDesignImageFocusStep(design, user.id) { outage }.process(SetDesignImageFocusStep.Focus(image.id, 100))
        }

        assertTrue(result is Result.Success, "the change was refused: $result")
        val after = images(design).single()
        assertEquals(100, after.focalY)
        assertEquals(Color.BLUE, middleOfCard(after.cardFileId))
    }

    @Test
    fun `an image with no focal point is drawn as before, with no point on it`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val client = app()

        val page = client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText()
        val form = client.get("/designs/$design/edit") { addAuthCookie(this) }.bodyAsText()

        assertNull(images(design).single().focalY)
        assertFalse("--focus-y" in page, "the page placed an image nobody gave a point")
        assertFalse("--focus-y" in form, "the form placed an image nobody gave a point")
        assertFalse("Back to the middle" in form)
    }

    @Test
    fun `back to the middle forgets the point and cuts the card from the middle again`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val image = images(design).single()
        val client = app()
        client.post("/designs/$design/images/${image.id}/focus?y=0") { addAuthCookie(this) }
        val set = images(design).single()
        assertEquals(Color.RED, middleOfCard(set.cardFileId))
        assertContains(client.get("/designs/$design/edit") { addAuthCookie(this) }.bodyAsText(), "Back to the middle")

        val response = client.post("/designs/$design/images/${image.id}/focus") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val after = images(design).single()
        assertNull(after.focalY)
        assertEquals(Color.GREEN, middleOfCard(after.cardFileId))
        assertGone(set.cardFileId)
        assertFalse("--focus-y" in client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText())
    }

    @Test
    fun `a point outside the image is held to its edge`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val image = images(design).single()

        val response = app().post("/designs/$design/images/${image.id}/focus?y=140") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(100, images(design).single().focalY)
    }

    @Test
    fun `a point in the middle is stored as no point`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val image = images(design).single()
        val client = app()
        client.post("/designs/$design/images/${image.id}/focus?y=20") { addAuthCookie(this) }

        val response = client.post("/designs/$design/images/${image.id}/focus?y=50") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(images(design).single().focalY)
        assertFalse("Back to the middle" in response.bodyAsText())
    }

    @Test
    fun `the form draws the phone's band over a tall headpiece, and nothing over one a phone shows whole`() = testApplication {
        val tall = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(tall)
        // 800 x 300 is wider than the band's 358 x 180, so a phone shows all of it.
        val wide = createDesign(IdeaVisibility.PRIVATE)
        runBlocking { AddDesignImageStep(wide, user.id).process(png(800, 300)) }
        val client = app()

        val tallForm = client.get("/designs/$tall/edit") { addAuthCookie(this) }.bodyAsText()
        val wideForm = client.get("/designs/$wide/edit") { addAuthCookie(this) }.bodyAsText()

        assertContains(tallForm, "design-images__window")
        assertContains(tallForm, "design-images__card-preview")
        assertContains(tallForm, "A phone shows the bright part")
        assertFalse("design-images__window" in wideForm, "a band was drawn over an image a phone does not cut")
        assertFalse("A phone shows the bright part" in wideForm)
        assertContains(wideForm, StoredFile.keyFor(images(wide).single().pageFileId))
    }

    @Test
    fun `a point that is not a number finds nothing and changes nothing`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val image = images(design).single()

        val response = app().post("/designs/$design/images/${image.id}/focus?y=top") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(image, images(design).single())
    }

    @Test
    fun `someone else cannot move the point of a design they can see, nor can a visitor`() = testApplication {
        val design = createDesign(IdeaVisibility.PUBLIC)
        addTallImage(design)
        val image = images(design).single()
        val client = app()

        val stranger = client.post("/designs/$design/images/${image.id}/focus?y=0") { addAuthCookie(this, stranger) }
        val visitor = client.post("/designs/$design/images/${image.id}/focus?y=0")

        assertEquals(HttpStatusCode.Forbidden, stranger.status)
        assertTrue(visitor.status.value in 300..499, "a visitor's focus was answered ${visitor.status}")
        assertEquals(image, images(design).single())
    }

    @Test
    fun `the point of an image from another design cannot be moved through this one`() = testApplication {
        val mine = createDesign(IdeaVisibility.PRIVATE)
        val other = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(other)
        val image = images(other).single()

        val response = app().post("/designs/$mine/images/${image.id}/focus?y=0") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(image, images(other).single())
    }

    @Test
    fun `a reported image's point cannot be moved, so its card is never cut again`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addTallImage(design)
        val image = images(design).single()
        hide(image.pageFileId)

        val response = app().post("/designs/$design/images/${image.id}/focus?y=0") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        val after = images(design).single()
        assertEquals(image.cardFileId to null, after.cardFileId to after.focalY)
    }

    // --- Who sees it ----------------------------------------------------------------------------

    @Test
    fun `a private design's image is rendered for its owner and for nobody else`() = testApplication {
        val design = createDesign(IdeaVisibility.PRIVATE)
        addImage(design)
        addImage(design)
        val keys = images(design).flatMap { listOf(it.pageFileId, it.cardFileId) }.map { StoredFile.keyFor(it) }
        val client = app()

        val ownerPage = client.get("/designs/$design") { addAuthCookie(this) }.bodyAsText()
        val ownerList = client.get("/designs?query=$tag") { addAuthCookie(this) }.bodyAsText()
        images(design).forEach { assertContains(ownerPage, StoredFile.keyFor(it.pageFileId), message = "the owner's page is missing an image") }
        assertContains(ownerList, StoredFile.keyFor(images(design).first().cardFileId), message = "the owner's card is missing its headpiece")

        val readers: List<Pair<String, HttpRequestBuilder.() -> Unit>> = listOf(
            "another player" to { addAuthCookie(this, stranger) },
            "a visitor" to {},
        )
        readers.forEach { (who, auth) ->
            listOf("/designs/$design", "/designs?query=$tag", "/designs", "/designs/$design/edit").forEach { path ->
                val body = client.get(path) { auth() }.bodyAsText()
                keys.forEach { key -> assertFalse(key in body, "$who was shown $key on $path") }
            }
        }
    }

    @Test
    fun `a shared design's images are rendered for everyone, signed out included`() = testApplication {
        val design = createDesign(IdeaVisibility.PUBLIC)
        addImage(design)
        addImage(design)
        val (headpiece, gallery) = images(design)
        val client = app()

        listOf<HttpRequestBuilder.() -> Unit>({ addAuthCookie(this, stranger) }, {}).forEach { auth ->
            val page = client.get("/designs/$design") { auth() }.bodyAsText()
            assertContains(page, StoredFile.keyFor(headpiece.pageFileId))
            assertContains(page, StoredFile.keyFor(gallery.pageFileId))
            assertContains(client.get("/designs?query=$tag") { auth() }.bodyAsText(), StoredFile.keyFor(headpiece.cardFileId))
        }
    }

    @Test
    fun `a reported image is shown to nobody, its card thumbnail included, and its owner is told why`() = testApplication {
        val design = createDesign(IdeaVisibility.PUBLIC)
        addImage(design)
        addImage(design)
        val (reported, other) = images(design)
        // A report names the page size, the file the report link sits beside (MCO-780).
        hide(reported.pageFileId)
        val client = app()

        listOf<HttpRequestBuilder.() -> Unit>({ addAuthCookie(this) }, { addAuthCookie(this, stranger) }, {}).forEach { auth ->
            val page = client.get("/designs/$design") { auth() }.bodyAsText()
            val list = client.get("/designs?query=$tag") { auth() }.bodyAsText()
            listOf(reported.pageFileId, reported.cardFileId).map { StoredFile.keyFor(it) }.forEach { key ->
                assertFalse(key in page, "the reported image is on the page")
                assertFalse(key in list, "the reported image's thumbnail is on the card")
            }
            // The rest of the gallery stays, each beside its report link.
            assertContains(page, StoredFile.keyFor(other.pageFileId))
            assertContains(page, "/files/report?file=${other.pageFileId}")
        }

        val form = client.get("/designs/$design/edit") { addAuthCookie(this) }.bodyAsText()
        assertContains(form, "hidden until it is reviewed")
        assertFalse(StoredFile.keyFor(reported.pageFileId) in form)
    }

    private fun hide(file: UUID) = runBlocking {
        DatabaseSteps.update<UUID>(
            SafeSQL.update("UPDATE stored_file SET status = 'HIDDEN' WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setObject(1, id) },
        ).process(file)
    }

    // --- Helpers --------------------------------------------------------------------------------

    private fun ApplicationTestBuilder.app() = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }

    private suspend fun HttpClient.upload(
        design: Int,
        bytes: ByteArray,
        as_: TokenProfile? = user,
        query: String = "",
    ): HttpResponse = post("/designs/$design/images$query") {
        if (as_ != null) addAuthCookie(this, as_)
        // The whole design form rides along in the real page; the route reads only the image.
        setBody(MultiPartFormDataContent(formData {
            append("name", "Unrelated form field")
            // The other slots' inputs, empty, as the real form posts them alongside the chosen one.
            append("image", ByteArray(0), Headers.build {
                append(HttpHeaders.ContentDisposition, "form-data; name=\"image\"; filename=\"\"")
                append(HttpHeaders.ContentType, "application/octet-stream")
            })
            append("image", bytes, Headers.build {
                append(HttpHeaders.ContentDisposition, "form-data; name=\"image\"; filename=\"shot.png\"")
                append(HttpHeaders.ContentType, "image/png")
            })
        }))
    }

    private fun addImage(design: Int): Int = runBlocking {
        when (val added = AddDesignImageStep(design, user.id).process(png(400, 300))) {
            is Result.Success -> added.value
            is Result.Failure -> fail("could not add an image: ${added.error}")
        }
    }

    /**
     * A 200 x 600 portrait in three bands, red, green and blue, top to bottom. Its card is a 200 px
     * square cut from it, so the band in the card's middle says where it was cut.
     */
    private fun addTallImage(design: Int): Int = runBlocking {
        val image = BufferedImage(200, 600, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        listOf(Color.RED, Color.GREEN, Color.BLUE).forEachIndexed { i, color ->
            g.color = color
            g.fillRect(0, i * 200, 200, 200)
        }
        g.dispose()
        val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        when (val added = AddDesignImageStep(design, user.id).process(bytes)) {
            is Result.Success -> added.value
            is Result.Failure -> fail("could not add an image: ${added.error}")
        }
    }

    /** The band in the middle of a stored card, rounded to red, green or blue (JPEG moves it a little). */
    private fun middleOfCard(card: UUID): Color {
        val decoded = decode(card)
        val rgb = Color(decoded.getRGB(decoded.width / 2, decoded.height / 2))
        return listOf(Color.RED, Color.GREEN, Color.BLUE).maxBy { band ->
            band.red * rgb.red + band.green * rgb.green + band.blue * rgb.blue
        }
    }

    private fun images(design: Int): List<DesignImage> = runBlocking { GetDesignImagesStep.process(design).getOrThrow() }

    private fun stored(id: UUID): StoredFile = runBlocking { GetStoredFileStep.process(id).getOrThrow() }

    private fun decode(id: UUID): BufferedImage = runBlocking {
        ImageIO.read(ByteArrayInputStream(assertNotNull(store.get(StoredFile.keyFor(id)))))
    }

    private fun assertGone(id: UUID) = runBlocking {
        assertNull(store.get(StoredFile.keyFor(id)), "the bytes of $id are still stored")
        assertTrue(GetStoredFileStep.process(id) is Result.Failure, "the row for $id is still there")
    }

    private fun png(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color(90, 140, 60)
        g.fillRect(0, 0, width, height)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun createDesign(visibility: IdeaVisibility): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility, is_active
                ) VALUES (?, 'd', 'FARM', ?::jsonb, 'MID_GAME', ?::jsonb, '{}', ?, 0.0, 0, ?, TRUE)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, "Pictured Farm $tag ${UUID.randomUUID().toString().take(4)}")
                stmt.setString(2, """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""")
                stmt.setString(3, """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}""")
                stmt.setInt(4, user.id)
                stmt.setString(5, visibility.name)
            }
        ).process(Unit)
        (result as Result.Success).value
    }
}
