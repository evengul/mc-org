package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import app.mcorg.pipeline.idea.schematics.DroppedSchematic
import app.mcorg.pipeline.idea.schematics.GetDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.MAX_UNSAVED_SCHEMATICS
import app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsInput
import app.mcorg.pipeline.idea.schematics.SaveDesignSchematicsStep
import app.mcorg.pipeline.idea.schematics.StageSchematicsStep
import app.mcorg.pipeline.idea.schematics.schematicFileName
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
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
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
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-455 — a design keeps the .litematic files it was built from, and says where it came from.
 *
 * Through the real router, against Garage. What a private design's file must never do is reach
 * someone else's HTML: the signed URL is the only key to the bytes, so the visibility tests assert
 * on the stored file's object key, which every signed URL for it contains.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignSchematicsIT : WithUser() {

    private val store: FileStore = S3FileStore(GarageContainer.config)
    private lateinit var litematic: ByteArray
    private lateinit var stranger: TokenProfile

    @BeforeAll
    fun setUp() {
        FileStorage.useForTests(store)
        litematic = javaClass.getResourceAsStream("/litematica-test.litematic")!!.readBytes()
        stranger = createExtraUser()
    }

    @AfterAll
    fun tearDown() {
        FileStorage.useForTests(null)
    }

    // --- Dropping and saving ----------------------------------------------------------------------

    @Test
    fun `a dropped file is stored at once, listed in the form, and kept by Save`() = testApplication {
        val owner = createExtraUser()
        val client = app()

        val dropped = client.post("/designs/create/litematic") {
            addAuthCookie(this, owner)
            setBody(MultiPartFormDataContent(formData {
                append("litematicFile", litematic, Headers.build {
                    append(HttpHeaders.ContentDisposition, "form-data; name=\"litematicFile\"; filename=\"Witch farm v2.litematic\"")
                    append(HttpHeaders.ContentType, "application/octet-stream")
                })
            }))
        }
        assertEquals(HttpStatusCode.OK, dropped.status)
        val body = dropped.bodyAsText()
        // The materials as before, and the file appended to the kept list beside them.
        assertContains(body, "item-req")
        assertContains(body, """hx-target="#design-files-list" hx-swap="beforeend"""")
        val fileId = UUID.fromString(assertNotNull(Regex("""name="designFile" value="([0-9a-f-]{36})"""").find(body)).groupValues[1])
        assertContains(body, "Witch farm v2.litematic")
        assertEquals(owner.id, stored(fileId).ownerId)

        val saved = client.submitForm(
            "/designs/create",
            form(
                "name" to "Witch farm",
                "category" to "FARM",
                "credit" to "self",
                "designFile" to fileId.toString(),
                "designFileName[$fileId]" to "Witch farm v2.litematic",
            ),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val designId = assertNotNull(saved.headers["HX-Redirect"]).removePrefix("/designs/").toInt()

        val kept = schematics(designId).files.single()
        assertEquals(fileId, kept.file.id)
        assertEquals("Witch farm v2.litematic", kept.name)

        // The page offers it, as the name it was uploaded under, with the credit and the report link.
        val page = client.get("/designs/$designId") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(page, StoredFile.keyFor(fileId))
        assertContains(page, "/files/report?file=$fileId")
        assertContains(page, "by ${owner.minecraftUsername}")

        // And the edit form lists it again, so the next Save keeps it.
        val edit = client.get("/designs/$designId/edit") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(edit, """name="designFile" value="$fileId"""")
    }

    @Test
    fun `a build-time variant's file records the variant's name`() = testApplication {
        val owner = createExtraUser()
        val fileId = stage(owner)

        val saved = app().submitForm(
            "/designs/create",
            form(
                "name" to "Iron farm",
                "category" to "FARM",
                "productionMode[0][kind]" to "BUILD_TIME",
                "productionMode[0][name]" to "4 modules",
                "designFile" to fileId.toString(),
                "designFileName[$fileId]" to "iron-4.litematic",
                "designFileVariant[$fileId]" to "0",
            ),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val designId = saved.headers["HX-Redirect"]!!.removePrefix("/designs/").toInt()
        assertEquals("4 modules", schematics(designId).files.single().variant)
    }

    @Test
    fun `an id someone else dropped is never kept`() = testApplication {
        val owner = createExtraUser()
        val theirs = stage(stranger)
        val design = createDesign(owner, IdeaVisibility.PRIVATE)

        val saved = app().submitForm(
            "/designs/$design/edit",
            form("name" to "Copied farm", "category" to "FARM", "designFile" to theirs.toString(), "designFileName[$theirs]" to "x.litematic"),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        assertTrue(schematics(design).files.isEmpty(), "a forged id was linked")
        assertNotNull(store.get(StoredFile.keyFor(theirs)), "their file was touched")
    }

    @Test
    fun `a file another design keeps cannot be taken by a second design`() = testApplication {
        val owner = createExtraUser()
        val first = createDesign(owner, IdeaVisibility.PRIVATE)
        val second = createDesign(owner, IdeaVisibility.PRIVATE)
        val fileId = keep(first, owner)

        app().submitForm(
            "/designs/$second/edit",
            form("name" to "Second", "category" to "FARM", "designFile" to fileId.toString(), "designFileName[$fileId]" to "x.litematic"),
        ) { addAuthCookie(this, owner); htmx() }

        assertTrue(schematics(second).files.isEmpty())
        assertEquals(fileId, schematics(first).files.single().file.id)
    }

    @Test
    fun `a file taken off the form is deleted by Save`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val fileId = keep(design, owner)

        val saved = app().submitForm(
            "/designs/$design/edit",
            form("name" to "Bare farm", "category" to "FARM"),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.OK, saved.status)
        assertTrue(schematics(design).files.isEmpty())
        assertGone(fileId)
    }

    // --- The source ---------------------------------------------------------------------------------

    @Test
    fun `when the maker offers the file at the source, Seam keeps the link and not the file`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val fileId = stage(owner)
        val client = app()

        val saved = client.submitForm(
            "/designs/$design/edit",
            form(
                "name" to "Patreon farm",
                "category" to "FARM",
                "source" to PATREON,
                "filesAtSource" to "on",
                "designFile" to fileId.toString(),
                "designFileName[$fileId]" to "paid.litematic",
            ),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        val kept = schematics(design)
        assertTrue(kept.files.isEmpty(), "a file only offered behind a link was re-hosted")
        assertTrue(kept.offeredAtSource)
        assertGone(fileId)

        val page = client.get("/designs/$design") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(page, "Get it there")
        assertContains(page, """href="$PATREON"""")
        assertContains(page, "from the maker's page")
    }

    @Test
    fun `saying the maker offers the file needs the link`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)

        val response = app().submitForm(
            "/designs/$design/edit",
            form("name" to "Patreon farm", "category" to "FARM", "filesAtSource" to "on"),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "Give the link where the maker offers the file.")
    }

    @Test
    fun `a source that is not a web link is refused, and an empty one saves`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val client = app()

        val refused = client.submitForm(
            "/designs/$design/edit",
            form("name" to "Farm", "category" to "FARM", "source" to "javascript:alert(1)"),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
        assertContains(refused.bodyAsText(), "That isn't a web link.")

        val saved = client.submitForm(
            "/designs/$design/edit",
            form("name" to "Farm", "category" to "FARM", "source" to ""),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, saved.status)
        assertNull(schematics(design).sourceUrl)
    }

    @Test
    fun `the source is shown on the page and beside a file, unknown author included`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PUBLIC, author = UNKNOWN_AUTHOR, source = DISCORD)
        keep(design, owner)

        val page = app().get("/designs/$design").bodyAsText()

        assertContains(page, "Source")
        assertContains(page, """href="$DISCORD"""")
        assertContains(page, "Author unknown · ")
        assertContains(page, "from the original post")
    }

    // --- World download at the source (MCO-838) ---------------------------------------------------

    @Test
    fun `a ticked world download shows beside the Source with the risk line, and editing keeps it`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val client = app()

        val saved = client.submitForm(
            "/designs/$design/edit",
            form("name" to "Spider farm", "category" to "FARM", "source" to DISCORD, "worldDownloadAtSource" to "on"),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        assertTrue(schematics(design).worldDownloadOffered)

        val page = client.get("/designs/$design") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(page, "World download at the source")
        assertContains(page, "Seam hasn't checked the files at the source. Download them at your own risk.")

        val edit = client.get("/designs/$design/edit") { addAuthCookie(this, owner) }.bodyAsText()
        assertTrue(
            Regex("""<input[^>]*name="worldDownloadAtSource"[^>]*checked""").containsMatchIn(edit),
            "the edit form lost the ticked box",
        )

        // Saving the form as it was posted back, box unticked, takes the marker off.
        client.submitForm(
            "/designs/$design/edit",
            form("name" to "Spider farm", "category" to "FARM", "source" to DISCORD),
        ) { addAuthCookie(this, owner); htmx() }
        assertFalse(schematics(design).worldDownloadAtSource)
        val unticked = client.get("/designs/$design") { addAuthCookie(this, owner) }.bodyAsText()
        assertFalse(unticked.contains("World download at the source"))
        assertFalse(unticked.contains("own risk"))
    }

    @Test
    fun `a ticked world download with no Source says nothing on the page and is kept for later`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val client = app()

        val saved = client.submitForm(
            "/designs/$design/edit",
            form("name" to "Spider farm", "category" to "FARM", "worldDownloadAtSource" to "on"),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
        assertTrue(schematics(design).worldDownloadAtSource)

        val page = client.get("/designs/$design") { addAuthCookie(this, owner) }.bodyAsText()
        assertFalse(page.contains("World download at the source"))
        assertFalse(page.contains("own risk"))
    }

    @Test
    fun `sharing needs a source unless it is credited I did, and saving never does`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val client = app()

        val taken = createDesign(owner, IdeaVisibility.PRIVATE, author = """{"type": "app.mcorg.domain.model.idea.Author.SingleAuthor", "name": "Mossbottom"}""")
        val refused = client.patch("/designs/$taken/public") { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
        assertContains(refused.bodyAsText(), "a link to where it came from")

        val own = createDesign(owner, IdeaVisibility.PRIVATE, author = """{"type": "app.mcorg.domain.model.idea.Author.SingleAuthor", "name": "${owner.minecraftUsername}"}""")
        assertEquals(HttpStatusCode.OK, client.patch("/designs/$own/public") { addAuthCookie(this, owner); htmx() }.status)

        setSource(taken, DISCORD)
        assertEquals(HttpStatusCode.OK, client.patch("/designs/$taken/public") { addAuthCookie(this, owner); htmx() }.status)
    }

    @Test
    fun `a design is found by its source link, and shared designs without one can be listed`() = testApplication {
        val owner = createExtraUser()
        val marker = UUID.randomUUID().toString().take(8)
        val traced = createDesign(owner, IdeaVisibility.PUBLIC, name = "Traced $marker", source = "https://discord.com/channels/9/9/$marker")
        val untraced = createDesign(owner, IdeaVisibility.PUBLIC, name = "Untraced $marker")
        val client = app()

        val found = client.get("/designs?query=discord.com/channels/9/9/$marker") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(found, "/designs/$traced\"")
        assertFalse("/designs/$untraced\"" in found)

        val missing = client.get("/designs?source=missing") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(missing, "/designs/$untraced\"")
        assertFalse("/designs/$traced\"" in missing, "a design with a source is listed as missing one")
    }

    // --- Who can download it -------------------------------------------------------------------------

    @Test
    fun `a private design's file is offered to its owner and to nobody else`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val key = StoredFile.keyFor(keep(design, owner))
        val client = app()

        assertContains(client.get("/designs/$design") { addAuthCookie(this, owner) }.bodyAsText(), key)
        listOf<HttpRequestBuilder.() -> Unit>({ addAuthCookie(this, stranger) }, {}).forEach { auth ->
            listOf("/designs/$design", "/designs/$design/edit").forEach { path ->
                assertFalse(key in client.get(path) { auth() }.bodyAsText(), "$path showed a private design's file")
            }
        }
    }

    @Test
    fun `a shared design's file is offered to everyone, signed out included`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PUBLIC, source = DISCORD)
        val fileId = keep(design, owner)
        val client = app()

        listOf<HttpRequestBuilder.() -> Unit>({ addAuthCookie(this, stranger) }, {}).forEach { auth ->
            val page = client.get("/designs/$design") { auth() }.bodyAsText()
            assertContains(page, StoredFile.keyFor(fileId))
            assertContains(page, "/files/report?file=$fileId")
        }
    }

    @Test
    fun `a reported file is offered to nobody, and the page says it was taken down`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PUBLIC, source = DISCORD)
        val fileId = keep(design, owner, name = "reported.litematic")
        hide(fileId)
        val client = app()

        listOf<HttpRequestBuilder.() -> Unit>({ addAuthCookie(this, owner) }, { addAuthCookie(this, stranger) }, {}).forEach { auth ->
            val page = client.get("/designs/$design") { auth() }.bodyAsText()
            assertFalse(StoredFile.keyFor(fileId) in page, "a reported file is downloadable")
            assertFalse("/files/report?file=$fileId" in page)
            assertContains(page, "reported.litematic was taken down.")
        }
        assertContains(client.get("/designs/$design/edit") { addAuthCookie(this, owner) }.bodyAsText(), "Reported, hidden until it is reviewed")
    }

    @Test
    fun `deleting a design deletes its files`() = testApplication {
        val owner = createExtraUser()
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val fileId = keep(design, owner)

        val response = app().delete("/designs/$design") { addAuthCookie(this, owner) }

        assertTrue(response.status.isSuccess(), "delete answered ${response.status}")
        assertGone(fileId)
    }

    // --- Files never saved -----------------------------------------------------------------------------

    @Test
    fun `a drop no design saved is swept a day later by the next drop`(): Unit = runBlocking {
        val owner = createExtraUser()
        val old = stage(owner)
        val recent = stage(owner)
        val design = createDesign(owner, IdeaVisibility.PRIVATE)
        val linked = keep(design, owner)
        age(old)
        age(linked)

        stage(owner)

        assertGone(old)
        assertNotNull(store.get(StoredFile.keyFor(recent)), "a drop from today was swept")
        assertNotNull(store.get(StoredFile.keyFor(linked)), "a saved design's file was swept")
    }

    @Test
    fun `one player can hold only so many unsaved drops`(): Unit = runBlocking {
        val owner = createExtraUser()
        val drops = List(MAX_UNSAVED_SCHEMATICS) { DroppedSchematic("f.litematic", litematic) }
        assertTrue(StageSchematicsStep(owner.id).process(drops) is Result.Success)

        val refused = StageSchematicsStep(owner.id).process(listOf(DroppedSchematic("one more.litematic", litematic)))

        assertTrue(refused is Result.Failure, "the cap let one more through")
    }

    @Test
    fun `a file name is made safe to save under`() {
        assertEquals("farm.litematic", schematicFileName("../../etc/farm.litematic"))
        assertEquals("schematic.litematic", schematicFileName(null))
        assertEquals("Witch farm (v2).litematic", schematicFileName("Witch farm (v2).litematic"))
        assertEquals("ab.litematic", schematicFileName("a\"\r\nb"))
    }

    // --- Helpers ---------------------------------------------------------------------------------------

    private fun ApplicationTestBuilder.app() = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }

    private fun HttpRequestBuilder.htmx() = header("HX-Request", "true")

    private fun form(vararg pairs: Pair<String, String>): Parameters =
        ParametersBuilder().apply { pairs.forEach { (k, v) -> append(k, v) } }.build()

    private fun stage(owner: TokenProfile, name: String = "farm.litematic"): UUID = runBlocking {
        when (val staged = StageSchematicsStep(owner.id).process(listOf(DroppedSchematic(name, litematic)))) {
            is Result.Success -> staged.value.single().fileId
            is Result.Failure -> fail("could not stage a file: ${staged.error}")
        }
    }

    private fun keep(design: Int, owner: TokenProfile, name: String = "farm.litematic"): UUID = runBlocking {
        val fileId = stage(owner, name)
        val saved = SaveDesignSchematicsStep().process(
            SaveDesignSchematicsInput(design, owner.id, listOf(DesignFormFile(fileId, name, null)), schematics(design).sourceUrl, false)
        )
        if (saved is Result.Failure) fail("could not keep a file: ${saved.error}")
        fileId
    }

    private fun schematics(design: Int) = runBlocking { GetDesignSchematicsStep.process(design).getOrThrow() }

    private fun stored(id: UUID): StoredFile = runBlocking { GetStoredFileStep.process(id).getOrThrow() }

    private suspend fun assertGone(id: UUID) {
        assertNull(store.get(StoredFile.keyFor(id)), "the bytes of $id are still stored")
        assertTrue(GetStoredFileStep.process(id) is Result.Failure, "the row for $id is still there")
    }

    private fun hide(file: UUID) = runBlocking {
        DatabaseSteps.update<UUID>(
            SafeSQL.update("UPDATE stored_file SET status = 'HIDDEN' WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setObject(1, id) },
        ).process(file)
    }

    private fun age(file: UUID) = runBlocking {
        DatabaseSteps.update<UUID>(
            SafeSQL.update("UPDATE stored_file SET created_at = now() - interval '2 days' WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setObject(1, id) },
        ).process(file)
    }

    private fun setSource(design: Int, url: String) = runBlocking {
        DatabaseSteps.update<Int>(
            SafeSQL.update("UPDATE ideas SET source_url = ? WHERE id = ?"),
            parameterSetter = { statement, id -> statement.setString(1, url); statement.setInt(2, id) },
        ).process(design)
    }

    /** A design with a material list and all versions, so only the credit and source decide sharing. */
    private fun createDesign(
        owner: TokenProfile,
        visibility: IdeaVisibility,
        name: String = "Schematic Farm ${UUID.randomUUID().toString().take(6)}",
        author: String = UNKNOWN_AUTHOR,
        source: String? = null,
    ): Int = runBlocking {
        val id = (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility, is_active, source_url
                ) VALUES (?, 'd', 'FARM', ?::jsonb, 'MID_GAME', ?::jsonb, '{}', ?, 0.0, 0, ?, TRUE, ?)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, author)
                stmt.setString(3, """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}""")
                stmt.setInt(4, owner.id)
                stmt.setString(5, visibility.name)
                stmt.setString(6, source)
            }
        ).process(Unit) as Result.Success).value
        DatabaseSteps.update<Int>(
            SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, 'minecraft:stone', 64)"),
            parameterSetter = { stmt, ideaId -> stmt.setInt(1, ideaId) },
        ).process(id)
        id
    }

    private companion object {
        const val DISCORD = "https://discord.com/channels/1/2/3"
        const val PATREON = "https://www.patreon.com/posts/witch-farm-1"
        const val UNKNOWN_AUTHOR = """{"type": "app.mcorg.domain.model.idea.Author.Unknown"}"""
    }
}
