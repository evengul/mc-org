package app.mcorg.presentation.handler.idea

import app.mcorg.pipeline.Result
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
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals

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

    @BeforeAll
    fun readFixture() {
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
        }
    }
}
