package app.mcorg.presentation.handler.idea

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-642 — the library lives at `/designs`. The old `/ideas` address is gone, with no redirect:
 * nothing outside Seam linked to it yet.
 *
 * Driven through the real router, so the test pins what production registers rather than a
 * hand-built route.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignsRouteIT : WithUser() {

    private var designId: Int = 0

    @BeforeAll
    fun createDesign() {
        designId = runBlocking {
            val result = DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert(
                    """
                    INSERT INTO ideas (
                        name, description, category, author, difficulty,
                        minecraft_version_range, category_data, created_by,
                        rating_average, rating_count, visibility
                    ) VALUES ('Route Test Farm', 'd', 'FARM', ?::jsonb, 'MID_GAME', ?::jsonb, '{}', ?, 0.0, 0, 'PUBLIC')
                    RETURNING id
                    """.trimIndent()
                ),
                parameterSetter = { stmt, _ ->
                    stmt.setString(1, """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""")
                    stmt.setString(2, """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}""")
                    stmt.setInt(3, user.id)
                }
            ).process(Unit)
            (result as Result.Success).value
        }
    }

    // --- The new home ---------------------------------------------------------------------------

    @Test
    fun `the library answers at designs and links only to designs`() = testApplication {
        val response = app().get("/designs") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Route Test Farm")
        assertContains(body, "href=\"/designs/$designId\"")
        assertNoOldAddress(body)
    }

    @Test
    fun `a design answers at designs slash id and links only to designs`() = testApplication {
        val response = app().get("/designs/$designId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Route Test Farm")
        assertContains(body, "/designs/$designId/import/select")
        assertNoOldAddress(body)
    }

    @Test
    fun `the draft form answers under designs and links only to designs`() = testApplication {
        val client = app()
        // With no drafts, /designs/create makes one and sends you to its form.
        val create = client.get("/designs/create") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.Found, create.status)
        val formPath = create.headers["Location"].orEmpty()
        assertTrue(formPath.startsWith("/designs/drafts/"), "redirected to $formPath")

        val form = client.get(formPath) { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, form.status)
        val body = form.bodyAsText()
        assertContains(body, "/designs/create/litematic")
        assertNoOldAddress(body)
    }

    // --- The old address ------------------------------------------------------------------------

    @Test
    fun `the old address is gone`() = testApplication {
        // No redirect (owner, 2026-12-06): nothing outside Seam links to /ideas yet.
        val response = app().get("/ideas/$designId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    /** Unquoted on purpose: inline JS writes URLs in single quotes, hx-* attributes in double. */
    private fun assertNoOldAddress(body: String) =
        assertFalse(body.contains("/ideas"), "the page still links to /ideas")

    private fun ApplicationTestBuilder.app() = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }
}
