package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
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
 * MCO-311: an author without the reviewer role submits a design for review, and a reviewer
 * approves it or sends it back with a reason the author reads. Runs through the real router, so the
 * plugins on `IdeaHandler` are the ones under test.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignReviewIT : WithUser() {

    @BeforeEach
    fun cleanIdeas() {
        runBlocking {
            DatabaseSteps.update<Unit>(sql = SafeSQL.delete("DELETE FROM ideas"), parameterSetter = { _, _ -> }).process(Unit)
            DatabaseSteps.update<Unit>(sql = SafeSQL.delete("DELETE FROM notifications"), parameterSetter = { _, _ -> }).process(Unit)
        }
    }

    // --- The author ---------------------------------------------------------------------------

    @Test
    fun `an author without the role is offered Submit for review, not a dead end`() = testApplication {
        val author = createExtraUser()
        val ideaId = createIdea(author)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this, author) }.bodyAsText()

        assertContains(body, "Submit for review")
        assertContains(body, "A reviewer looks at it before it goes on the hub.")
        assertFalse(body.contains("limited to reviewers"), "the interim dead-end copy is gone")
        assertFalse(body.contains("Share with the community"))
    }

    @Test
    fun `submitting puts it in review, opens one review and tells every reviewer but the author`() = testApplication {
        val author = createExtraUser()
        val reviewer = createExtraUser("idea_reviewer")
        val ideaId = createIdea(author)

        val response = app().patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Waiting for review.")
        assertContains(body, "Withdraw")
        assertEquals(IdeaVisibility.PENDING_REVIEW, visibilityOf(ideaId))
        assertEquals(1, openReviews(ideaId))
        assertEquals(1, notificationsFor(reviewer.id, "idea_submitted"))
        assertEquals(0, notificationsFor(author.id, "idea_submitted"))
    }

    @Test
    fun `a design missing what sharing needs cannot be submitted, and says what it needs`() = testApplication {
        val author = createExtraUser()
        val ideaId = createIdea(author, withMaterials = false)

        val response = app().patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }

        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
        assertEquals(0, openReviews(ideaId))
        assertContains(response.bodyAsText(), "design-sharing")
    }

    @Test
    fun `only the author submits`() = testApplication {
        val author = createExtraUser()
        val ideaId = createIdea(author)
        val client = app()

        val stranger = client.patch("/designs/$ideaId/review") { addAuthCookie(this, createExtraUser()); htmx() }
        val superadmin = client.patch("/designs/$ideaId/review") { addAuthCookie(this, createExtraUser("superadmin")); htmx() }

        assertEquals(HttpStatusCode.NotFound, stranger.status)
        assertEquals(HttpStatusCode.Forbidden, superadmin.status)
        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
    }

    @Test
    fun `submitting twice writes one review`() = testApplication {
        val author = createExtraUser()
        val ideaId = createIdea(author)
        val client = app()

        client.patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }
        val again = client.patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }

        assertContains(again.bodyAsText(), "Waiting for review.")
        assertEquals(1, openReviews(ideaId))
    }

    @Test
    fun `withdrawing takes it back to private with no reason shown`() = testApplication {
        val author = createExtraUser()
        val ideaId = createIdea(author)
        val client = app()
        client.patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }

        val body = client.patch("/designs/$ideaId/review/withdraw") { addAuthCookie(this, author); htmx() }.bodyAsText()

        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
        assertEquals(0, openReviews(ideaId))
        assertContains(body, "Submit for review")
        assertFalse(body.contains("sent it back"))
    }

    @Test
    fun `making a waiting design private or public by the old routes leaves it waiting`() = testApplication {
        val author = createExtraUser("idea_reviewer")
        val ideaId = createIdea(author, visibility = IdeaVisibility.PENDING_REVIEW)
        openReview(ideaId, author.id)
        val client = app()

        client.patch("/designs/$ideaId/private") { addAuthCookie(this, author); htmx() }
        client.patch("/designs/$ideaId/public") { addAuthCookie(this, author); htmx() }

        assertEquals(IdeaVisibility.PENDING_REVIEW, visibilityOf(ideaId))
        assertEquals(1, openReviews(ideaId))
    }

    // --- Who sees a waiting design ------------------------------------------------------------

    @Test
    fun `a reviewer opens a waiting design and gets the Review section, anyone else gets 404`() = testApplication {
        val client = app()
        val author = createExtraUser()
        val ideaId = client.submitted(author)

        val asReviewer = client.get("/designs/$ideaId") { addAuthCookie(this, createExtraUser("idea_reviewer")) }
        val asStranger = client.get("/designs/$ideaId") { addAuthCookie(this, createExtraUser()) }

        assertEquals(HttpStatusCode.OK, asReviewer.status)
        val body = asReviewer.bodyAsText()
        assertContains(body, "id=\"design-review\"")
        assertContains(body, "Approve and share")
        assertContains(body, "${author.minecraftUsername} submitted it on")
        assertFalse(body.contains("id=\"design-sharing\""), "a reviewer gets Review, not the owner's Sharing")
        assertEquals(HttpStatusCode.NotFound, asStranger.status)
    }

    // --- The reviewer -------------------------------------------------------------------------

    @Test
    fun `approving shares it, closes the review and tells the author`() = testApplication {
        val client = app()
        val author = createExtraUser()
        val ideaId = client.submitted(author)
        val reviewer = createExtraUser("idea_reviewer")

        val response = client.patch("/designs/$ideaId/review/approve") { addAuthCookie(this, reviewer); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "Shared with the community.")
        assertEquals(IdeaVisibility.PUBLIC, visibilityOf(ideaId))
        assertEquals(0, openReviews(ideaId))
        assertEquals("APPROVED", lastDecision(ideaId))
        assertEquals(1, notificationsFor(author.id, "idea_approved"))
    }

    @Test
    fun `someone without the role cannot approve or send back`() = testApplication {
        val client = app()
        val author = createExtraUser()
        val ideaId = client.submitted(author)

        val approve = client.patch("/designs/$ideaId/review/approve") { addAuthCookie(this, author); htmx() }
        val sendBack = client.submitForm("/designs/$ideaId/review/send-back", parameters { append("reason", "no") }) {
            addAuthCookie(this, author); htmx()
        }

        assertEquals(HttpStatusCode.Forbidden, approve.status)
        assertEquals(HttpStatusCode.Forbidden, sendBack.status)
        assertEquals(IdeaVisibility.PENDING_REVIEW, visibilityOf(ideaId))
    }

    @Test
    fun `sending back needs a reason`() = testApplication {
        val client = app()
        val author = createExtraUser()
        val ideaId = client.submitted(author)

        val response = client.submitForm("/designs/$ideaId/review/send-back", parameters { append("reason", "   ") }) {
            addAuthCookie(this, createExtraUser("idea_reviewer")); htmx()
        }

        assertTrue(response.status.value in 400..499, "was ${response.status}")
        assertContains(response.bodyAsText(), "Say what to change")
        assertEquals(IdeaVisibility.PENDING_REVIEW, visibilityOf(ideaId))
    }

    @Test
    fun `sending back makes it private, and the author reads the reason on the page and the shelf`() = testApplication {
        val client = app()
        val author = createExtraUser()
        val ideaId = client.submitted(author)
        val reason = "The reference video is a different iron farm."

        val response = client.submitForm("/designs/$ideaId/review/send-back", parameters { append("reason", reason) }) {
            addAuthCookie(this, createExtraUser("idea_reviewer")); htmx()
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "Sent back.")
        assertEquals(IdeaVisibility.PRIVATE, visibilityOf(ideaId))
        assertEquals(1, notificationsFor(author.id, "idea_sent_back"))

        val page = client.get("/designs/$ideaId") { addAuthCookie(this, author) }.bodyAsText()
        assertContains(page, "A reviewer sent it back on")
        assertContains(page, reason)
        assertContains(page, "Submit again")

        val shelf = client.get("/designs") { addAuthCookie(this, author) }.bodyAsText()
        assertContains(shelf, "design-row__vis\">Sent back<")

        // Submitting again hides the old reason: it is waiting again.
        val again = client.patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }.bodyAsText()
        assertContains(again, "Waiting for review.")
        assertFalse(again.contains(reason))
    }

    @Test
    fun `a decision on a design no longer waiting writes nothing`() = testApplication {
        val client = app()
        val author = createExtraUser()
        val ideaId = client.submitted(author)
        val reviewer = createExtraUser("idea_reviewer")
        client.patch("/designs/$ideaId/review/approve") { addAuthCookie(this, reviewer); htmx() }

        client.submitForm("/designs/$ideaId/review/send-back", parameters { append("reason", "late") }) {
            addAuthCookie(this, reviewer); htmx()
        }

        assertEquals(IdeaVisibility.PUBLIC, visibilityOf(ideaId))
        assertEquals("APPROVED", lastDecision(ideaId))
    }

    // --- The queue ----------------------------------------------------------------------------

    @Test
    fun `the queue lists other authors' waiting designs oldest first, and Designs says how many`() = testApplication {
        val client = app()
        val reviewer = createExtraUser("idea_reviewer")
        val first = client.submitted(createExtraUser(), name = "Witch Hut Farm")
        val second = client.submitted(createExtraUser(), name = "Guardian XP Farm")
        client.submitted(reviewer, name = "My Own Farm")
        createIdea(createExtraUser(), name = "Never Submitted")

        val queue = client.get("/designs/review") { addAuthCookie(this, reviewer) }.bodyAsText()
        assertContains(queue, "2 designs, oldest first")
        val firstAt = queue.indexOf("href=\"/designs/$first\"")
        val secondAt = queue.indexOf("href=\"/designs/$second\"")
        assertTrue(firstAt in 0 until secondAt, "oldest first: $first at $firstAt, $second at $secondAt")
        assertFalse(queue.contains("My Own Farm"))
        assertFalse(queue.contains("Never Submitted"))

        val designs = client.get("/designs") { addAuthCookie(this, reviewer) }.bodyAsText()
        assertContains(designs, "2 designs are waiting for review.")
    }

    @Test
    fun `the queue is for reviewers, and nobody else is told what waits`() = testApplication {
        val client = app()
        val player = createExtraUser()
        client.submitted(createExtraUser())

        val queue = client.get("/designs/review") { addAuthCookie(this, player) }
        val designs = client.get("/designs") { addAuthCookie(this, player) }.bodyAsText()

        assertEquals(HttpStatusCode.Forbidden, queue.status)
        assertFalse(designs.contains("waiting for review"))
    }

    @Test
    fun `an empty queue says so in one line`() = testApplication {
        val client = app()
        val body = client.get("/designs/review") { addAuthCookie(this, createExtraUser("idea_reviewer")) }.bodyAsText()

        assertContains(body, "Nothing is waiting for review.")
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

    /** A design its author has submitted, through the route. */
    private fun HttpClient.submitted(author: TokenProfile, name: String = "Iron Farm"): Int {
        val ideaId = createIdea(author, name = name)
        runBlocking {
            val response = patch("/designs/$ideaId/review") { addAuthCookie(this, author); htmx() }
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        }
        return ideaId
    }

    private fun visibilityOf(ideaId: Int): IdeaVisibility = runBlocking {
        (GetIdeaStep.process(ideaId) as Result.Success).value.visibility
    }

    private fun count(sql: SafeSQL, set: (java.sql.PreparedStatement) -> Unit): Int = runBlocking {
        val result = DatabaseSteps.query<Unit, Int>(
            sql = sql,
            parameterSetter = { st, _ -> set(st) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun openReviews(ideaId: Int) =
        count(SafeSQL.select("SELECT COUNT(*) FROM idea_reviews WHERE idea_id = ? AND decided_at IS NULL")) { it.setInt(1, ideaId) }

    private fun notificationsFor(userId: Int, type: String) =
        count(SafeSQL.select("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = ?")) {
            it.setInt(1, userId)
            it.setString(2, type)
        }

    private fun lastDecision(ideaId: Int): String? = runBlocking {
        val result = DatabaseSteps.query<Int, String?>(
            sql = SafeSQL.select("SELECT decision FROM idea_reviews WHERE idea_id = ? AND decided_at IS NOT NULL ORDER BY decided_at DESC, id DESC LIMIT 1"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { rs -> if (rs.next()) rs.getString(1) else null },
        ).process(ideaId)
        (result as Result.Success).value
    }

    private fun openReview(ideaId: Int, by: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO idea_reviews (idea_id, submitted_by) VALUES (?, ?)"),
            parameterSetter = { st, _ -> st.setInt(1, ideaId); st.setInt(2, by) },
        ).process(Unit)
    }

    private fun createIdea(
        owner: TokenProfile,
        name: String = "Iron Farm",
        visibility: IdeaVisibility = IdeaVisibility.PRIVATE,
        withMaterials: Boolean = true,
    ): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility, source_url
                ) VALUES (?, 'A design', ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, ?, 'https://discord.com/channels/1/2/3')
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, IdeaCategory.FARM.name)
                stmt.setString(3, """{"name": "Mossbottom", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""")
                stmt.setString(4, IdeaDifficulty.MID_GAME.name)
                stmt.setString(5, """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}""")
                stmt.setInt(6, owner.id)
                stmt.setString(7, visibility.name)
            }
        ).process(Unit)
        val ideaId = (result as Result.Success).value
        if (withMaterials) {
            // A material, so the design meets what sharing needs (MCO-640).
            DatabaseSteps.update<Int>(
                sql = SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, 'minecraft:stone', 64)"),
                parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            ).process(ideaId)
        }
        ideaId
    }
}
