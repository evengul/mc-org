package app.mcorg.storage

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.storage.GarageContainer
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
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
import kotlin.test.fail

/**
 * MCO-780 end to end, through the real router: a report from someone signed out hides the file
 * everywhere a page could offer it ([FileStorage.signedUrl]), and the operator restores or removes
 * it from the admin page.
 *
 * No page offers a stored file yet (MCO-645 adds images, MCO-455 downloads), so "hidden
 * everywhere" is asserted where every one of those pages will get its URL: `signedUrl`.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class FileReportIT : WithUser() {
    private val store = S3FileStore(GarageContainer.config)

    @BeforeAll
    fun useGarage() = FileStorage.useForTests(store)

    @AfterAll
    fun restoreStore() = FileStorage.useForTests(null)

    // --- Reporting ------------------------------------------------------------------------------

    @Test
    fun `the form is readable signed out and lists the reasons`() = testApplication {
        val file = storedImage()
        val response = app().get("/files/report?file=${file.id}")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        FileReportReason.entries.forEach { assertContains(body, "value=\"${it.name}\"") }
        assertContains(body, "name=\"contact\"")
    }

    @Test
    fun `a signed-out report hides the file at once and keeps the bytes`() = testApplication {
        val file = storedImage()
        assertNotNull(FileStorage.signedUrl(file), "offered before the report")

        val response = app().report(file.id, FileReportReason.NOT_MY_CONSENT, contact = "builder@example.com")

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "report-file-done")
        val reread = reread(file.id)
        assertEquals(FileStatus.HIDDEN, reread.status)
        assertNull(FileStorage.signedUrl(reread), "a hidden file is offered nowhere")
        assertNotNull(store.get(file.key), "hidden, not deleted")

        val report = openReports().single { it.file.id == file.id }
        assertEquals(FileReportReason.NOT_MY_CONSENT, report.reason)
        assertEquals("builder@example.com", report.contact)
        assertNull(report.reporterUsername)
    }

    @Test
    fun `a signed-in report records who sent it`() = testApplication {
        val file = storedImage()

        app().report(file.id, FileReportReason.PAID_CONTENT) { addAuthCookie(this) }

        val report = openReports().single { it.file.id == file.id }
        assertEquals(user.minecraftUsername, report.reporterUsername)
        assertNull(report.contact)
    }

    @Test
    fun `a report without a reason is refused and hides nothing`() = testApplication {
        val file = storedImage()

        val response = app().submitForm("/files/report", parameters { append("file", file.id.toString()) })

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertContains(response.bodyAsText(), "Choose why")
        assertEquals(FileStatus.OFFERED, reread(file.id).status)
    }

    @Test
    fun `a report posted from another site is refused and hides nothing`() = testApplication {
        val file = storedImage()

        val response = app().report(file.id, FileReportReason.OTHER) { header(HttpHeaders.Origin, "https://elsewhere.example") }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(FileStatus.OFFERED, reread(file.id).status)
    }

    @Test
    fun `reporting a file that is not offered says so`() = testApplication {
        val response = app().report(UUID.randomUUID(), FileReportReason.OTHER)

        assertEquals(HttpStatusCode.Gone, response.status)
        assertContains(response.bodyAsText(), "report-file-gone")
    }

    @Test
    fun `reports are limited per address, signed in or not`() = testApplication {
        val client = app()
        val file = storedImage()
        repeat(SeamRateLimit.FILE_REPORT_BURST.limit) {
            assertEquals(HttpStatusCode.OK, client.report(file.id, FileReportReason.OTHER).status, "report ${it + 1}")
        }

        val over = client.report(file.id, FileReportReason.OTHER) { addAuthCookie(this) }
        assertEquals(HttpStatusCode.TooManyRequests, over.status)
    }

    // --- The admin queue ------------------------------------------------------------------------

    @Test
    fun `the admin page lists an open report with its reason and contact`() = testApplication {
        val client = app()
        val file = storedImage()
        client.report(file.id, FileReportReason.HARMFUL, contact = "discord: someone")

        val body = client.get("/admin") { addAuthCookie(this, admin) }.bodyAsText()

        assertContains(body, "file-report-")
        assertContains(body, FileReportReason.HARMFUL.label)
        assertContains(body, "discord: someone")
        assertContains(body, "/admin/files/${file.id}/restore")
    }

    @Test
    fun `restore offers the file again and forgets the contact`() = testApplication {
        val client = app()
        val file = storedImage()
        client.report(file.id, FileReportReason.OTHER, contact = "me@example.com")

        val response = client.post("/admin/files/${file.id}/restore") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(response.bodyAsText().contains("/admin/files/${file.id}/"), "the file has left the queue")
        assertNotNull(FileStorage.signedUrl(reread(file.id)), "offered again")
        assertEquals(listOf(Resolved("RESTORED", contact = null)), resolutions(file.id))
    }

    @Test
    fun `remove deletes the bytes, keeps the row and closes every report on the file`() = testApplication {
        val client = app()
        val file = storedImage()
        client.report(file.id, FileReportReason.OTHER, contact = "a")
        client.report(file.id, FileReportReason.PAID_CONTENT)

        val response = client.delete("/admin/files/${file.id}") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(store.get(file.key), "the bytes are gone")
        val reread = reread(file.id)
        assertEquals(FileStatus.REMOVED, reread.status)
        assertNull(FileStorage.signedUrl(reread))
        assertNull(FileStorage.signedUrlForReview(reread))
        assertEquals(listOf(Resolved("REMOVED", null), Resolved("REMOVED", null)), resolutions(file.id))

        val again = client.report(file.id, FileReportReason.OTHER)
        assertEquals(HttpStatusCode.Gone, again.status, "a removed file cannot be reported again")
    }

    @Test
    fun `only a superadmin can restore or remove`() = testApplication {
        val client = app()
        val file = storedImage()
        client.report(file.id, FileReportReason.OTHER)

        assertEquals(HttpStatusCode.NotFound, client.post("/admin/files/${file.id}/restore") { addAuthCookie(this) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/admin/files/${file.id}") { addAuthCookie(this) }.status)
        assertEquals(FileStatus.HIDDEN, reread(file.id).status)
        assertNotNull(store.get(file.key))
    }

    // --- Fixtures -------------------------------------------------------------------------------

    private val admin by lazy { createExtraUser("superadmin") }

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }

    private suspend fun HttpClient.report(
        fileId: UUID,
        reason: FileReportReason,
        contact: String? = null,
        block: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse = submitForm(
        "/files/report",
        parameters {
            append("file", fileId.toString())
            append("reason", reason.name)
            contact?.let { append("contact", it) }
        },
        block = block,
    )

    private fun storedImage(): StoredFile = runBlocking {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64)
        when (val result = StoreFileStep(ownerId = user.id, kind = FileKind.IMAGE, field = "file", store = { store }).process(bytes)) {
            is Result.Success -> result.value
            is Result.Failure -> fail("could not store the fixture: ${result.error}")
        }
    }

    private fun reread(id: UUID): StoredFile = runBlocking {
        GetStoredFileStep.process(id).getOrNull() ?: fail("no row for $id")
    }

    private fun openReports(): List<OpenFileReport> = runBlocking {
        GetOpenFileReportsStep.process(Unit).getOrNull() ?: fail("could not read the queue")
    }

    private data class Resolved(val resolution: String?, val contact: String?)

    private fun resolutions(id: UUID): List<Resolved> = runBlocking {
        DatabaseSteps.query<UUID, List<Resolved>>(
            SafeSQL.select("SELECT resolution, contact FROM file_report WHERE stored_file_id = ? ORDER BY id"),
            parameterSetter = { statement, fileId -> statement.setObject(1, fileId) },
            resultMapper = { rs -> buildList { while (rs.next()) add(Resolved(rs.getString("resolution"), rs.getString("contact"))) } },
        ).process(id).getOrNull() ?: fail("could not read the reports")
    }
}
