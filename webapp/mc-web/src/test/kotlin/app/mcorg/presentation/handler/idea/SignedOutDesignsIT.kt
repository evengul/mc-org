package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.cookie
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-691 — a visitor who is not signed in can browse the designs and open a shared one. Writing
 * stays behind sign-in, and with no one signed in the visibility rule is "shared only".
 *
 * Driven through the real router, so what is pinned is what production registers: which routes
 * are open is AuthPlugin's decision, made on the resolved route.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class SignedOutDesignsIT : WithUser() {

    /** Other classes share this database, so the names are this run's own. */
    private val tag = UUID.randomUUID().toString().take(8)
    private val sharedName = "Shared Farm $tag"
    private val privateName = "Private Farm $tag"

    private lateinit var owner: TokenProfile
    private var shared = 0
    private var private = 0
    private var mine = 0
    private var deleted = 0

    @BeforeAll
    fun createDesigns() {
        owner = createExtraUser()
        shared = createIdea(sharedName, IdeaVisibility.PUBLIC, owner)
        private = createIdea(privateName, IdeaVisibility.PRIVATE, owner)
        mine = createIdea("My Private Farm $tag", IdeaVisibility.PRIVATE, user)
        deleted = createIdea("Deleted Farm $tag", IdeaVisibility.PUBLIC, owner, active = false)
        addComment(shared, owner, "Runs at 38k an hour $tag")
    }

    // --- The catalog ----------------------------------------------------------------------------

    @Test
    fun `a visitor sees the shared designs and none of the private ones`() = testApplication {
        val response = app().get("/designs")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, sharedName)
        assertFalse(body.contains(privateName), "a private design is listed signed out")
        assertFalse(body.contains("My Private Farm $tag"), "someone's private design is listed signed out")
    }

    @Test
    fun `a visitor's catalog has no shelf of their own and no way to create`() = testApplication {
        val body = app().get("/designs").bodyAsText()

        assertFalse(body.contains("+ New design"), "New design is offered to a visitor")
        assertFalse(body.contains(">Yours<"), "a visitor gets a shelf of their own")
        assertFalse(body.contains("Shared with the community"), "a single shelf still has a heading")
        assertTrue(Regex("""\d+ shared designs?""").containsMatchIn(body), "no meta line counting what is shared")
    }

    @Test
    fun `a visitor can search and filter the catalog`() = testApplication {
        val client = app()

        val search = client.get("/designs?query=$tag")
        assertEquals(HttpStatusCode.OK, search.status)
        assertContains(search.bodyAsText(), sharedName)
        assertFalse(search.bodyAsText().contains(privateName))

        val category = client.get("/designs?category=FARM")
        assertEquals(HttpStatusCode.OK, category.status)
        assertContains(category.bodyAsText(), sharedName)
    }

    @Test
    fun `the catalog is indexable`() = testApplication {
        assertFalse(app().get("/designs").bodyAsText().contains("noindex"))
    }

    // --- The visitor's shell --------------------------------------------------------------------

    @Test
    fun `a visitor's header offers sign-in that returns to the same page`() = testApplication {
        val body = app().get("/designs/$shared").bodyAsText()

        val back = "/auth/sign-in?redirect_to=%2Fdesigns%2F$shared"
        assertContains(body, "href=\"$back\"")
        assertContains(body, "Not signed in")
        assertContains(body, "Sign in with Microsoft")
        assertContains(body, "Signing in brings you back to this page.")
        assertFalse(body.contains("Sign out"), "a visitor is offered Sign out")
        assertFalse(body.contains("href=\"/profile\""), "a visitor is offered Profile")
        assertFalse(body.contains("href=\"/worlds\""), "a visitor is offered Worlds")
    }

    // --- A shared design ------------------------------------------------------------------------

    @Test
    fun `a visitor can open a shared design, with every write turned into a sign-in`() = testApplication {
        val response = app().get("/designs/$shared")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, sharedName)
        assertContains(body, "Seam turns its materials into a gathering plan in one of your worlds.")
        assertContains(body, "Sign in to import")
        assertContains(body, "Sign in to comment")
        // The comments are read, the form is not drawn.
        assertContains(body, "Runs at 38k an hour $tag")
        assertFalse(body.contains("hx-post=\"/designs/$shared/comments\""), "the comment form is drawn signed out")
        // No world select: it would name worlds. No owner controls.
        assertFalse(body.contains("design-import-world"), "the world select is drawn signed out")
        assertFalse(body.contains("id=\"design-visibility\""), "the Visibility row is drawn signed out")
        assertFalse(body.contains("id=\"design-edit\""), "Edit is drawn signed out")
        assertFalse(body.contains("id=\"design-sharing\""), "Sharing is drawn signed out")
        assertFalse(body.contains("hx-delete=\"/designs/$shared\""), "Delete is drawn signed out")
        assertFalse(body.contains("noindex"), "a shared design is not indexable")
    }

    @Test
    fun `a private design, a deleted one and one that never existed are the same 404 to a visitor`() = testApplication {
        val client = app()
        val bodies = listOf(private, deleted, Int.MAX_VALUE).map { id ->
            val response = client.get("/designs/$id")
            assertEquals(HttpStatusCode.NotFound, response.status, "design $id")
            response.bodyAsText()
        }

        bodies.forEach { body ->
            assertContains(body, "Page not found")
            assertContains(body, "A design that isn't shared can only be opened by the player who made it.")
            assertContains(body, "Browse designs")
            assertFalse(body.contains(privateName))
        }
    }

    @Test
    fun `another signed-in player gets the same 404 for a private design`() = testApplication {
        val response = app().get("/designs/$private") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertContains(response.bodyAsText(), "A design that isn't shared can only be opened by the player who made it.")
    }

    // --- Writes stay behind sign-in -------------------------------------------------------------

    @Test
    fun `every write and every other page still sends a visitor to sign in`() = testApplication {
        val client = app()
        val refused: List<Pair<String, suspend HttpClient.() -> HttpResponse>> = listOf(
            "GET create" to { get("/designs/create") },
            "POST create" to { post("/designs/create") },
            "GET edit" to { get("/designs/$shared/edit") },
            "POST edit" to { post("/designs/$shared/edit") },
            "GET import review" to { get("/designs/$shared/import/review?worldId=1") },
            "POST import" to { post("/designs/$shared/import") },
            "POST comment" to { post("/designs/$shared/comments") },
            "PATCH public" to { patch("/designs/$private/public") },
            "PATCH private" to { patch("/designs/$shared/private") },
            "DELETE design" to { delete("/designs/$shared") },
            "GET worlds" to { get("/worlds") },
        )

        refused.forEach { (name, request) ->
            val response = client.request()
            assertEquals(HttpStatusCode.Found, response.status, name)
            assertTrue(response.headers[HttpHeaders.Location].orEmpty().startsWith("/auth/sign-in"), "$name went to ${response.headers[HttpHeaders.Location]}")
        }
    }

    @Test
    fun `a bad cookie on a design page reads it signed out rather than bouncing`() = testApplication {
        val response = app().get("/designs/$shared") { cookie(AUTH_COOKIE, "not-a-token") }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "Sign in to import")
    }

    // --- Signed in, nothing changes -------------------------------------------------------------

    @Test
    fun `a signed-in player still sees their own private designs and their owner controls`() = testApplication {
        val client = app()

        val catalog = client.get("/designs") { addAuthCookie(this) }
        assertContains(catalog.bodyAsText(), "My Private Farm $tag")
        assertContains(catalog.bodyAsText(), "+ New design")

        val page = client.get("/designs/$mine") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, page.status)
        val body = page.bodyAsText()
        assertContains(body, "id=\"design-edit\"")
        assertContains(body, "id=\"design-visibility\"")
        assertContains(body, "hx-post=\"/designs/$mine/comments\"")
        assertFalse(body.contains("Sign in to"), "a signed-in player is asked to sign in")
        // A private design is never indexable, even for its owner.
        assertContains(body, "noindex")
        // Drawn for one person, so never kept by a shared cache.
        assertTrue(page.headers.getAll(HttpHeaders.CacheControl).orEmpty().any { "private" in it })
    }

    @Test
    fun `a visitor's page is not marked private to a cache`() = testApplication {
        val response = app().get("/designs/$shared")

        assertNull(response.headers.getAll(HttpHeaders.CacheControl)?.firstOrNull { "private" in it })
    }

    // --- Rate limit -----------------------------------------------------------------------------

    @Test
    fun `a visitor is limited, a signed-in player is not`() = testApplication {
        val client = app()
        val limit = SeamRateLimit.DESIGN_READ_SIGNED_OUT.limit
        // A missing design is the cheapest read; the limit runs before it anyway.
        repeat(limit) { assertEquals(HttpStatusCode.NotFound, client.get("/designs/${Int.MAX_VALUE}").status, "call ${it + 1}") }

        val over = client.get("/designs")
        assertEquals(HttpStatusCode.TooManyRequests, over.status)
        assertTrue(over.headers[HttpHeaders.RetryAfter] != null)

        val signedIn = client.get("/designs") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, signedIn.status)
    }

    // --- Fixtures -------------------------------------------------------------------------------

    private fun ApplicationTestBuilder.app() = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }

    private fun createIdea(name: String, visibility: IdeaVisibility, by: TokenProfile, active: Boolean = true): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility, is_active
                ) VALUES (?, 'd', 'FARM', ?::jsonb, 'MID_GAME', ?::jsonb, '{}', ?, 0.0, 0, ?, ?)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""")
                stmt.setString(3, """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}""")
                stmt.setInt(4, by.id)
                stmt.setString(5, visibility.name)
                stmt.setBoolean(6, active)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun addComment(ideaId: Int, by: TokenProfile, content: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO idea_comments (idea_id, commenter_id, commenter_name, content) VALUES (?, ?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setInt(2, by.id)
                stmt.setString(3, by.minecraftUsername)
                stmt.setString(4, content)
            }
        ).process(Unit)
    }
}
