package app.mcorg.presentation.handler.idea

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-624 — the controls on a design's page, and the one on its draft form, each do what they
 * show. Runs through the real router, so a plugin dropped from `IdeaHandler` fails here rather
 * than only in a hand-built route tree.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class IdeaPageControlsIT : WithUser() {

    @BeforeEach
    fun cleanIdeas() {
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM ideas"),
                parameterSetter = { _, _ -> }
            ).process(Unit)
        }
        CacheManager.ideaExists.invalidateAll()
        CacheManager.ideaCommentExists.invalidateAll()
    }

    // --- Deleting a design --------------------------------------------------------------------

    @Test
    fun `the owner can delete their design`() = testApplication {
        val ideaId = createIdea(user)

        val response = app().delete("/designs/$ideaId") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(ideaExists(ideaId), "the owner's delete should remove the design")
    }

    @Test
    fun `another signed-in user cannot delete someone else's design`() = testApplication {
        // The ownership check was `.map { if (owner) success else failure }`, which wraps the
        // failure in a success and lets every request through: any signed-in user could delete
        // any public design.
        val owner = createExtraUser()
        val ideaId = createIdea(owner)

        val response = app().delete("/designs/$ideaId") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(ideaExists(ideaId), "a refused delete must not have deleted anything")
    }

    @Test
    fun `a superadmin who is not the owner cannot delete the design`() = testApplication {
        val owner = createExtraUser()
        val ideaId = createIdea(owner)
        val admin = createExtraUser("superadmin")

        val response = app().delete("/designs/$ideaId") { addAuthCookie(this, admin); htmx() }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(ideaExists(ideaId), "only the owner may delete a design")
    }

    @Test
    fun `a refused design delete reaches the screen as an alert`() = testApplication {
        val owner = createExtraUser()
        val ideaId = createIdea(owner)

        val response = app().delete("/designs/$ideaId") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertContains(response.bodyAsText(), "hx-swap-oob=\"afterbegin:#alert-container\"")
    }

    // --- Which delete buttons a reader sees ---------------------------------------------------

    @Test
    fun `the owner sees Delete on their design`() = testApplication {
        val ideaId = createIdea(user)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "hx-delete=\"/designs/$ideaId\"")
    }

    @Test
    fun `a superadmin sees Edit but not Delete on someone else's design`() = testApplication {
        // The server refuses the delete for anyone but the owner, so the button is the owner's
        // alone. Edit (revert to a draft) does admit superadmins.
        val owner = createExtraUser()
        val ideaId = createIdea(owner)
        val admin = createExtraUser("superadmin")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this, admin) }.bodyAsText()

        assertFalse(body.contains("hx-delete=\"/designs/$ideaId\""), "the delete button should be the owner's alone")
        assertContains(body, "hx-post=\"/designs/$ideaId/revert\"")
    }

    @Test
    fun `the design's owner sees Delete on a comment someone else left`() = testApplication {
        val commenter = createExtraUser()
        val ideaId = createIdea(user)
        val commentId = createComment(ideaId, commenter)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "hx-delete=\"/designs/$ideaId/comments/$commentId\"")
    }

    @Test
    fun `a superadmin sees Delete on any comment`() = testApplication {
        val owner = createExtraUser()
        val ideaId = createIdea(owner)
        val commentId = createComment(ideaId, owner)
        val admin = createExtraUser("superadmin")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this, admin) }.bodyAsText()

        assertContains(body, "hx-delete=\"/designs/$ideaId/comments/$commentId\"")
    }

    @Test
    fun `a reader who is neither commenter nor owner sees no Delete on a comment`() = testApplication {
        val owner = createExtraUser()
        val ideaId = createIdea(owner)
        val commentId = createComment(ideaId, owner)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("hx-delete=\"/designs/$ideaId/comments/$commentId\""))
    }

    // --- Deleting a comment: what comes back --------------------------------------------------

    @Test
    fun `deleting your own comment gives you the comment form back`() = testApplication {
        val ideaId = createIdea(createExtraUser())
        val commentId = createComment(ideaId, user)

        val response = app().delete("/designs/$ideaId/comments/$commentId") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "id=\"idea-comment-input-section\"")
    }

    @Test
    fun `the owner deleting another's comment keeps their own comment state`() = testApplication {
        // The owner has commented already, so they must not be handed a second comment form —
        // one comment per user per design is a unique constraint.
        val commenter = createExtraUser()
        val ideaId = createIdea(user)
        createComment(ideaId, user)
        val theirs = createComment(ideaId, commenter)

        val response = app().delete("/designs/$ideaId/comments/$theirs") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(
            response.bodyAsText().contains("id=\"idea-comment-input-section\""),
            "the comment form belongs to whoever lost their comment, not to the moderator",
        )
    }

    // --- Favourite ----------------------------------------------------------------------------

    @Test
    fun `Favourite answers with the button, so it can be clicked again`() = testApplication {
        val ideaId = createIdea(createExtraUser())
        val client = app()

        val first = client.put("/designs/$ideaId/favourite") { addAuthCookie(this); htmx() }.bodyAsText()

        assertEquals(1, Regex("<button").findAll(first).count(), "should answer with one button; was: $first")
        assertContains(first, "id=\"idea-favorite-button\"")
        assertContains(first, "hx-put=\"/designs/$ideaId/favourite\"")
        assertContains(first, "Favourite (1)")
        assertFalse(first.contains("Favorite"), "one spelling: Favourite")

        val second = client.put("/designs/$ideaId/favourite") { addAuthCookie(this); htmx() }.bodyAsText()

        assertContains(second, "Favourite (0)")
    }

    // --- Team members on the draft form -------------------------------------------------------

    @Test
    fun `Add Team Member returns the next row and a button for the one after`() = testApplication {
        val body = app().get("/designs/create/team-member-field?index=1") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, body.status)
        val html = body.bodyAsText()
        assertContains(html, "name=\"teamMembers[1][name]\"")
        assertContains(html, "name=\"teamMembers[1][role]\"")
        assertContains(html, "name=\"teamMembers[1][contributions]\"")
        assertContains(html, "hx-swap-oob=\"true\"")
        assertContains(html, "/designs/create/team-member-field?index=2")
    }

    @Test
    fun `Add Team Member refuses an index that is not a non-negative number`() = testApplication {
        val client = app()

        val missing = client.get("/designs/create/team-member-field") { addAuthCookie(this); htmx() }
        val negative = client.get("/designs/create/team-member-field?index=-1") { addAuthCookie(this); htmx() }
        val text = client.get("/designs/create/team-member-field?index=two") { addAuthCookie(this); htmx() }

        // A missing or malformed value is a 400 and an out-of-range one a 422 (`handlePipeline`'s
        // mapping); either way no row comes back.
        listOf(missing, negative, text).forEach { response ->
            assertTrue(response.status.value in 400..499, "should refuse; was ${response.status}")
            assertFalse(response.bodyAsText().contains("teamMembers["), "a refusal must not add a row")
        }
    }

    @Test
    fun `Add Team Member requires signing in`() = testApplication {
        val response = app().get("/designs/create/team-member-field?index=1")

        assertFalse(response.status == HttpStatusCode.OK, "a signed-out request must not get the fragment")
        assertFalse(response.bodyAsText().contains("teamMembers[1][name]"))
    }

    // --- Helpers ------------------------------------------------------------------------------

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }

    private fun HttpRequestBuilder.htmx() = header("HX-Request", "true")

    private fun ideaExists(ideaId: Int): Boolean = runBlocking {
        val result = DatabaseSteps.query<Int, Boolean>(
            sql = SafeSQL.select("SELECT EXISTS(SELECT 1 FROM ideas WHERE id = ?)"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) },
        ).process(ideaId)
        (result as Result.Success).value
    }

    private fun createComment(ideaId: Int, commenter: TokenProfile): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO idea_comments (idea_id, commenter_id, commenter_name, content)
                VALUES (?, ?, ?, 'Nice build') RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setInt(2, commenter.id)
                stmt.setString(3, commenter.minecraftUsername)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createIdea(owner: TokenProfile): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility
                ) VALUES (?, 'A design', ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, 'PUBLIC')
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, "Design for ${owner.id}")
                stmt.setString(2, IdeaCategory.FARM.name)
                stmt.setString(
                    3,
                    """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}"""
                )
                stmt.setString(4, IdeaDifficulty.MID_GAME.name)
                stmt.setString(
                    5,
                    """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
                )
                stmt.setInt(6, owner.id)
            }
        ).process(Unit)
        (result as Result.Success).value
    }
}
