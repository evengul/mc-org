package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.pipeline.idea.form.GetDesignFormDataStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * MCO-837 — a design credits people per part of it, beside its designer, through the real form,
 * the design page and an edit.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignCreditsIT : WithUser() {

    /** The first design of the run (MCO-837): designer unknown, five credit lines. */
    private val firstDesign = listOf(
        "name" to "Credited shulker loader",
        "category" to "FARM",
        "credit" to "unknown",
        "designCredit[0][role]" to "Optimisations",
        "designCredit[0][names]" to "Unknown",
        "designCredit[1][role]" to "6x shulker box loader",
        "designCredit[1][names]" to "unknown-user",
        "designCredit[2][role]" to "Shulker box crafter",
        "designCredit[2][names]" to "AcaciaMeow, Mangelious, Oawa, viommm",
        "designCredit[3][role]" to "Inspiration",
        "designCredit[3][names]" to "Ilmango",
        "designCredit[4][role]" to "Original concept",
        "designCredit[4][names]" to "MethodZz",
    )

    @Test
    fun `the first design's credits save, show on its page in order, and survive an edit`() = testApplication {
        val author = createExtraUser()
        val client = app()
        val created = client.submitForm(url = "/designs/create", formParameters = form(firstDesign)) {
            addAuthCookie(this, author); header("HX-Request", "true")
        }
        assertEquals(HttpStatusCode.OK, created.status)
        val ideaId = created.headers["HX-Redirect"]?.removePrefix("/designs/")?.toIntOrNull()
        assertNotNull(ideaId, "redirected to the new design")

        val expected = listOf(
            DesignCredit("Optimisations"),
            DesignCredit("6x shulker box loader"),
            DesignCredit("Shulker box crafter", listOf("AcaciaMeow", "Mangelious", "Oawa", "viommm")),
            DesignCredit("Inspiration", listOf("Ilmango")),
            DesignCredit("Original concept", listOf("MethodZz")),
        )
        val idea = idea(ideaId)
        assertEquals(Author.Unknown, idea.author)
        assertEquals(expected, idea.credits)

        val page = client.get("/designs/$ideaId") { addAuthCookie(this, author) }.bodyAsText()
        assertContains(page, "Author unknown")
        val credits = page.substringAfter("<dt>Credits</dt>", "").substringBefore("</dd>")
        val lines = credits.split("""<span class="design-facts__credit">""").drop(1)
            .map { it.replace(Regex("<[^>]+>"), "").trim() }
        assertEquals(
            listOf(
                "Optimisations: unknown",
                "6x shulker box loader: unknown",
                "Shulker box crafter: AcaciaMeow, Mangelious, Oawa, viommm",
                "Inspiration: Ilmango",
                "Original concept: MethodZz",
            ),
            lines,
        )
        assertFalse(page.contains("by AcaciaMeow"), "a credit is not the designer")

        // The edit form carries them back, and saving it unchanged keeps them.
        val editForm = client.get("/designs/$ideaId/edit") { addAuthCookie(this, author) }.bodyAsText()
        assertContains(editForm, """value="AcaciaMeow, Mangelious, Oawa, viommm"""")
        val data = runBlocking { (GetDesignFormDataStep.process(ideaId) as Result.Success).value }
        assertEquals(expected, data?.credits)

        val saved = client.submitForm(
            url = "/designs/$ideaId/edit",
            formParameters = form(firstDesign.filterNot { it.first.startsWith("designCredit[0]") }),
        ) { addAuthCookie(this, author); header("HX-Request", "true") }
        assertTrue(saved.status.value < 400, "edit saved: ${saved.status}")
        assertEquals(expected.drop(1), idea(ideaId).credits)
    }

    @Test
    fun `a design without credits shows no Credits on its page`() = testApplication {
        val author = createExtraUser()
        val client = app()
        val created = client.submitForm(
            url = "/designs/create",
            formParameters = form(listOf("name" to "Uncredited farm", "category" to "FARM", "credit" to "unknown")),
        ) { addAuthCookie(this, author); header("HX-Request", "true") }
        val ideaId = created.headers["HX-Redirect"]?.removePrefix("/designs/")?.toIntOrNull()
        assertNotNull(ideaId)
        assertEquals(emptyList(), idea(ideaId).credits)

        val page = client.get("/designs/$ideaId") { addAuthCookie(this, author) }.bodyAsText()
        assertFalse(page.contains("<dt>Credits</dt>"), "no Credits row")
        assertFalse(page.contains("design-facts__credit"))
    }

    @Test
    fun `names with no role are refused, and the row comes back with them and the reason`() = testApplication {
        val author = createExtraUser()
        val response = app().submitForm(
            url = "/designs/create",
            formParameters = form(
                listOf(
                    "name" to "Half-credited farm",
                    "category" to "FARM",
                    "designCredit[0][role]" to "Inspiration",
                    "designCredit[0][names]" to "Ilmango",
                    "designCredit[4][role]" to "",
                    "designCredit[4][names]" to "MethodZz",
                )
            ),
        ) { addAuthCookie(this, author); header("HX-Request", "true") }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, """name="designCredit[1][names]" value="MethodZz"""")
        assertContains(body, """<a href="#design-credits">Credits: say what they did""")
        // At the row it is about.
        val row = body.substringAfter("""name="designCredit[1][names]"""").substringBefore("""class="design-credit"""")
        assertContains(row, "Say what they did")
    }

    @Test
    fun `searching a name finds a design that credits them`() = testApplication {
        val author = createExtraUser()
        val client = app()
        client.submitForm(url = "/designs/create", formParameters = form(firstDesign)) {
            addAuthCookie(this, author); header("HX-Request", "true")
        }
        val results = client.get("/designs?query=mangelious") { addAuthCookie(this, author) }.bodyAsText()
        assertContains(results, "Credited shulker loader")
    }

    private fun idea(ideaId: Int) = runBlocking {
        when (val result = GetIdeaStep.process(ideaId)) {
            is Result.Failure -> fail("could not read design $ideaId: ${result.error}")
            is Result.Success -> result.value
        }
    }

    private fun form(pairs: List<Pair<String, String>>): Parameters =
        ParametersBuilder().apply { pairs.forEach { (k, v) -> append(k, v) } }.build()

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }
}
