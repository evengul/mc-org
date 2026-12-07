package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.handleGetIdeas
import app.mcorg.pipeline.idea.handleSearchIdeas
import app.mcorg.pipeline.idea.single.handleGetIdea
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.route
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

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class GetIdeasIT : WithUser() {

    @BeforeEach
    fun cleanIdeas() {
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM ideas"),
                parameterSetter = { _, _ -> }
            ).process(Unit)
        }
    }

    // --- GET /designs ---

    @Test
    fun `GET ideas returns 200 with pageShell and ideas-list-container`() = testApplication {
        createIdea("Iron Farm", IdeaCategory.FARM)
        createIdea("Gold Farm", IdeaCategory.FARM)

        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }

        val response = client.get("/designs") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "ideas-list-container")
        assertContains(body, "Iron Farm")
        assertContains(body, "Gold Farm")
        assertContains(body, "app-header")
    }

    @Test
    fun `the create entry point is visible to a user without the publishing role (MCO-291)`() = testApplication {
        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }

        // `user` holds no roles. Opening the route is not enough — the button that leads to it
        // must not be gated either, or creating stays unreachable in practice.
        val response = client.get("/designs") { addAuthCookie(this) }

        val body = response.bodyAsText()
        assertContains(body, "page-heading__actions")
        assertContains(body, "New design")
        assertContains(body, "/designs/create")
    }

    @Test
    fun `GET ideas shows empty state when no ideas exist`() = testApplication {
        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }

        val response = client.get("/designs") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "No designs match your filters")
    }

    @Test
    fun `GET ideas page 2 returns correct slice`() = testApplication {
        // 25 ideas — page 1 has 20, page 2 has 5
        for (i in 1..25) {
            createIdea("Farm $i", IdeaCategory.FARM)
        }

        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }

        val response = client.get("/designs?page=2") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // Pagination controls should be rendered (more than 1 page)
        assertContains(body, "ideas-pagination")
    }

    @Test
    fun `GET ideas redirects unauthenticated user`() = testApplication {
        val client = createClient { followRedirects = false }

        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }

        val response = client.get("/designs")
        assertEquals(HttpStatusCode.Found, response.status)
    }

    // --- GET /designs/search (fragment) ---

    @Test
    fun `GET ideas search returns ideas-list-container fragment`() = testApplication {
        createIdea("Iron Farm", IdeaCategory.FARM)
        createIdea("Storage System", IdeaCategory.STORAGE)

        routing {
            install(AuthPlugin)
            route("/designs") {
                get("/search") { call.handleSearchIdeas() }
            }
        }

        val response = client.get("/designs/search") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "ideas-list-container")
        assertContains(body, "Iron Farm")
        assertContains(body, "Storage System")
    }

    @Test
    fun `GET ideas search filters by category`() = testApplication {
        createIdea("Iron Farm", IdeaCategory.FARM)
        createIdea("Storage System", IdeaCategory.STORAGE)

        routing {
            install(AuthPlugin)
            route("/designs") {
                get("/search") { call.handleSearchIdeas() }
            }
        }

        val response = client.get("/designs/search?category=FARM") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Iron Farm")
        assertFalse(body.contains("Storage System"))
    }

    @Test
    fun `GET ideas search page 2 returns correct slice and preserves pagination controls`() = testApplication {
        for (i in 1..25) {
            createIdea("Farm $i", IdeaCategory.FARM)
        }

        routing {
            install(AuthPlugin)
            route("/designs") {
                get("/search") { call.handleSearchIdeas() }
            }
        }

        val p1 = client.get("/designs/search?page=1") { addAuthCookie(this) }
        val p2 = client.get("/designs/search?page=2") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, p1.status)
        assertEquals(HttpStatusCode.OK, p2.status)

        val body1 = p1.bodyAsText()
        val body2 = p2.bodyAsText()

        // Both pages show pagination
        assertContains(body1, "ideas-pagination")
        assertContains(body2, "ideas-pagination")

        // Pages have different content — different ideas
        assertFalse(body1 == body2)
    }

    @Test
    fun `GET ideas search with credit=unknown lists only designs whose author is unknown (MCO-453)`() = testApplication {
        createIdea("Iron Farm", IdeaCategory.FARM)
        createIdea("Piglin Bartering Farm", IdeaCategory.FARM, UNKNOWN_AUTHOR)
        // Someone actually called "Unknown" is a name, and not what the filter is for.
        createIdea("Named Unknown Farm", IdeaCategory.FARM, """{"name": "Unknown", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""")

        routing {
            install(AuthPlugin)
            route("/designs") {
                get("/search") { call.handleSearchIdeas() }
            }
        }

        val body = client.get("/designs/search?credit=unknown") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Piglin Bartering Farm")
        assertFalse(body.contains("Iron Farm"), "a credited design is not waiting for a credit")
        assertFalse(body.contains("Named Unknown Farm"), "a name that reads Unknown is still a name")
    }

    @Test
    fun `GET ideas with credit=unknown keeps the filter when the filter form searches (MCO-453)`() = testApplication {
        createIdea("Piglin Bartering Farm", IdeaCategory.FARM, UNKNOWN_AUTHOR)

        routing {
            install(AuthPlugin)
            route("/designs") {
                get { call.handleGetIdeas() }
            }
        }

        val filtered = client.get("/designs?credit=unknown") { addAuthCookie(this) }.bodyAsText()
        val plain = client.get("/designs") { addAuthCookie(this) }.bodyAsText()

        val form = Regex("""<form[^>]*id="idea-filter-form".*?</form>""", RegexOption.DOT_MATCHES_ALL)
        assertContains(form.find(filtered)!!.value, """name="credit" value="unknown"""")
        assertFalse(form.find(plain)!!.value.contains("""name="credit""""))
    }

    @Test
    fun `a card with an unknown author reads author unknown, never by Unknown (MCO-453)`() = testApplication {
        createIdea("Piglin Bartering Farm", IdeaCategory.FARM, UNKNOWN_AUTHOR)

        routing {
            install(AuthPlugin)
            route("/designs") {
                get("/search") { call.handleSearchIdeas() }
            }
        }

        val body = client.get("/designs/search") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Author unknown ·")
        assertFalse(body.contains("by Unknown", ignoreCase = true))
    }

    // --- GET /designs/:ideaId ---

    @Test
    fun `a design with an unknown author says so in its meta line (MCO-453)`() = testApplication {
        val ideaId = createIdea("Piglin Bartering Farm", IdeaCategory.FARM, UNKNOWN_AUTHOR)

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                get { call.handleGetIdea() }
            }
        }

        val body = client.get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Author unknown ·")
        assertFalse(Regex("""Author unknown · [^<]*·\s*<""").containsMatchIn(body), "an unrated design ends on its date")
        assertFalse(body.contains("by Unknown", ignoreCase = true))
    }

    @Test
    fun `GET idea detail returns 200 with idea content`() = testApplication {
        val ideaId = createIdea("Iron Farm", IdeaCategory.FARM)

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                get { call.handleGetIdea() }
            }
        }

        val response = client.get("/designs/$ideaId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Iron Farm")
        assertContains(body, "idea-detail")
        assertContains(body, "app-header")
        // The breadcrumb itself, not the nav link, which says Designs on every page.
        assertContains(body, Regex("""class="breadcrumb__item"[^>]*>Designs</a>"""))
    }

    // --- Helper ---

    // These tests exercise the hub listing, so fixtures are public. Visibility filtering has its
    // own coverage in GetIdeasByCategoryStepTest; the production default is PRIVATE.
    private fun createIdea(
        name: String,
        category: IdeaCategory,
        authorJson: String = """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""",
    ): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility
                ) VALUES (?, ?, ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, 'PUBLIC')
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, "Test description for $name")
                stmt.setString(3, category.name)
                stmt.setString(4, authorJson)
                stmt.setString(5, IdeaDifficulty.MID_GAME.name)
                stmt.setString(
                    6,
                    """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
                )
                stmt.setInt(7, user.id)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private companion object {
        const val UNKNOWN_AUTHOR = """{"type": "app.mcorg.domain.model.idea.Author.Unknown"}"""
    }
}
