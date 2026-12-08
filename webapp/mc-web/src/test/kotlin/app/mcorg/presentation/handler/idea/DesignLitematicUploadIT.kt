package app.mcorg.presentation.handler.idea

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.idea.createfragments.handleAcceptLitematicReview
import app.mcorg.pipeline.idea.createfragments.handleParseLitematica
import app.mcorg.pipeline.project.SchematicParseGate
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.post
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import app.mcorg.storage.FileStorage
import app.mcorg.storage.S3FileStore
import app.mcorg.test.storage.GarageContainer
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The design form's `.litematic` upload (MCO-448).
 *
 * The response is the whole list, not rows to append: a second upload that shares an item with
 * the first must add to that row, and only the server can see both quantities at once.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignLitematicUploadIT : WithUser() {

    private lateinit var litematicBytes: ByteArray
    private lateinit var fileItems: Map<String, Int>

    @AfterAll
    fun resetFileStorage() {
        FileStorage.useForTests(null)
    }

    @BeforeAll
    fun readFixture() {
        // The design form's upload keeps the files it parses (MCO-455), so it needs a bucket.
        FileStorage.useForTests(S3FileStore(GarageContainer.config))
        litematicBytes = javaClass.getResourceAsStream("/litematica-test.litematic")!!.readBytes()
        fileItems = runBlocking {
            (SchematicParseGate.shared.parse(listOf(litematicBytes)) as Result.Success).value.single().items
        }
    }

    @Test
    fun `a second upload adds to a row the list already has`() = testApplication {
        setupRoutes()
        val (itemId, fromFile) = fileItems.entries.first()

        val body = upload(
            "/designs/create/litematic",
            fields = listOf("itemRequirements[$itemId]" to "500", "itemRequirements[minecraft:kept]" to "7"),
        )

        assertEquals(listOf((500 + fromFile).toString()), hiddenValues(body, "itemRequirements[$itemId]"))
        assertEquals(listOf("7"), hiddenValues(body, "itemRequirements[minecraft:kept]"), "rows not in the file stay")
        assertEquals(1, Regex("""id="item-req-${Regex.escape(itemId)}"""").findAll(body).count(), "one row per item")
    }

    @Test
    fun `a build-time variant's list merges the same way, and ignores the base list`() = testApplication {
        setupRoutes()
        val (itemId, fromFile) = fileItems.entries.first()

        val body = upload(
            "/designs/create/litematic?mode=2",
            fields = listOf(
                "modeRequirements[2][$itemId]" to "100",
                "itemRequirements[$itemId]" to "9999",
                "modeRequirements[3][$itemId]" to "8888",
            ),
        )

        assertEquals(listOf((100 + fromFile).toString()), hiddenValues(body, "modeRequirements[2][$itemId]"))
        assertEquals(emptyList(), hiddenValues(body, "itemRequirements[$itemId]"))
        assertEquals(emptyList(), hiddenValues(body, "modeRequirements[3][$itemId]"))
    }

    @Test
    fun `one file renders no review`() = testApplication {
        setupRoutes()

        val body = upload("/designs/create/litematic", fields = emptyList())

        assertFalse(body.contains("litematic-review"), "no group chrome for one file")
        assertEquals(fileItems.size, Regex("""name="itemRequirements\[""").findAll(body).count())
    }

    @Test
    fun `several files open a review and leave the list as it was`() = testApplication {
        setupRoutes()

        val body = upload(
            "/designs/create/litematic",
            fields = listOf("itemRequirements[minecraft:kept]" to "7"),
            files = listOf("loader-overworld.litematic" to litematicBytes, "loader-nether.litematic" to litematicBytes),
        )

        assertEquals(listOf("7"), hiddenValues(body, "itemRequirements[minecraft:kept]"))
        assertEquals(1, Regex("""name="itemRequirements\[""").findAll(body).count(), "nothing added before Add")
        assertTrue(body.contains("""id="litematic-review-draft-item-list" hx-swap-oob="true""""), body)
        assertTrue(body.contains("loader-overworld") && body.contains("loader-nether"), "sections named by file")
        assertTrue(body.contains("""name="reviewSection[draft-item-list]""""))
        assertTrue(body.contains("""hx-post="/designs/create/litematic/accept""""))
    }

    @Test
    fun `adding a review sums the ticked sections into the list and closes it`() = testApplication {
        setupRoutes()

        val body = upload(
            "/designs/create/litematic/accept",
            fields = listOf(
                "itemRequirements[minecraft:stone]" to "10",
                "reviewSection[draft-item-list]" to "0",
                "reviewSection[draft-item-list]" to "1",
                "reviewRow[draft-item-list][0][minecraft:stone]" to "500",
                "reviewRow[draft-item-list][1][minecraft:stone]" to "200",
                "reviewRow[draft-item-list][1][minecraft:glass]" to "4",
                // Section 2 was unticked, so its rows count for nothing even though they posted.
                "reviewRow[draft-item-list][2][minecraft:stone]" to "9000",
                // Another list's open review rides along with the form and is not this list's.
                "reviewSection[mode-materials-0]" to "0",
                "reviewRow[mode-materials-0][0][minecraft:dirt]" to "64",
            ),
            files = emptyList(),
        )

        assertEquals(listOf("710"), hiddenValues(body, "itemRequirements[minecraft:stone]"))
        assertEquals(listOf("4"), hiddenValues(body, "itemRequirements[minecraft:glass]"))
        assertEquals(emptyList(), hiddenValues(body, "itemRequirements[minecraft:dirt]"))
        assertTrue(body.contains("""<div class="litematic-review-slot" id="litematic-review-draft-item-list" hx-swap-oob="true"></div>"""), body)
    }

    @Test
    fun `a variant's review adds to the variant's list`() = testApplication {
        setupRoutes()

        val body = upload(
            "/designs/create/litematic/accept?mode=1",
            fields = listOf(
                "reviewSection[mode-materials-1]" to "0",
                "reviewRow[mode-materials-1][0][minecraft:stone]" to "64",
                "reviewSection[draft-item-list]" to "0",
                "reviewRow[draft-item-list][0][minecraft:stone]" to "9000",
            ),
            files = emptyList(),
        )

        assertEquals(listOf("64"), hiddenValues(body, "modeRequirements[1][minecraft:stone]"))
        assertEquals(emptyList(), hiddenValues(body, "modeRequirements[1][minecraft:dirt]"))
    }

    private suspend fun ApplicationTestBuilder.upload(
        url: String,
        fields: List<Pair<String, String>>,
        files: List<Pair<String, ByteArray>> = listOf("loader.litematic" to litematicBytes),
    ): String {
        val response = client.post(url) {
            addAuthCookie(this)
            setBody(MultiPartFormDataContent(formData {
                fields.forEach { (name, value) -> append(name, value) }
                files.forEach { (fileName, bytes) ->
                    append("litematicFile", bytes, Headers.build {
                        append(HttpHeaders.ContentDisposition, "form-data; name=\"litematicFile\"; filename=\"$fileName\"")
                        append(HttpHeaders.ContentType, "application/octet-stream")
                    })
                }
            }))
        }
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status, body)
        return body
    }

    private fun hiddenValues(body: String, name: String): List<String> =
        Regex("""<input[^>]*name="${Regex.escape(name)}"[^>]*>""").findAll(body)
            .map { Regex("""value="([^"]*)"""").find(it.value)!!.groupValues[1] }
            .toList()

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            post("/designs/create/litematic") { call.handleParseLitematica() }
            post("/designs/create/litematic/accept") { call.handleAcceptLitematicReview() }
        }
    }
}
