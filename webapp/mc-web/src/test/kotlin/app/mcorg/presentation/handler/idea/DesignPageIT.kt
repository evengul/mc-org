package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.config.CacheManager
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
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
 * MCO-644 — a design's page, as its owner, another player and a superadmin see it. Runs through
 * the real router, so the plugins on `IdeaHandler` are the ones under test.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignPageIT : WithUser() {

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

    // --- Who sees what ------------------------------------------------------------------------

    @Test
    fun `the owner sees Edit, the visibility row, sharing and Delete design`() = testApplication {
        val ideaId = createIdea(user, visibility = "PRIVATE")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "id=\"design-edit\"")
        assertContains(body, "<dt>Visibility</dt>")
        assertContains(body, "id=\"design-sharing\"")
        assertContains(body, "Only you can see it and import it.")
        assertContains(body, "hx-delete=\"/designs/$ideaId\"")
        assertContains(body, ">Delete design<")
    }

    @Test
    fun `another player sees the design without owner controls`() = testApplication {
        val ideaId = createIdea(createExtraUser(), visibility = "PUBLIC")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("id=\"design-edit\""), "Edit is the owner's")
        assertFalse(body.contains("<dt>Visibility</dt>"), "visibility is the owner's business")
        assertFalse(body.contains("id=\"design-sharing\""), "sharing is the owner's")
        assertFalse(body.contains("hx-delete=\"/designs/$ideaId\""), "Delete is the owner's")
        assertContains(body, "<dt>Category</dt>")
        assertContains(body, "<dt>Works in</dt>")
        assertContains(body, "id=\"design-import\"")
    }

    @Test
    fun `a superadmin sees Edit and sharing but not Delete on someone else's design`() = testApplication {
        val ideaId = createIdea(createExtraUser(), visibility = "PUBLIC")
        val admin = createExtraUser("superadmin")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this, admin) }.bodyAsText()

        assertContains(body, "id=\"design-edit\"")
        assertContains(body, "id=\"design-sharing\"")
        assertFalse(body.contains("hx-delete=\"/designs/$ideaId\""), "the server refuses anyone but the owner")
    }

    @Test
    fun `the page has no rating distribution and no favourite button`() = testApplication {
        val ideaId = createIdea(user)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("Rating distribution"))
        assertFalse(body.contains("Favourite"))
        assertFalse(body.contains("Design details"))
    }

    // --- Import ---------------------------------------------------------------------------------

    @Test
    fun `the import panel is a labelled world select that opens the import review`() = testApplication {
        val worldId = createWorld("Design page fits", "1.21.4")
        val ideaId = createIdea(user, range = """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.LowerBounded", "from": {"type": "app.mcorg.domain.model.minecraft.MinecraftVersion.Release", "major": 1, "minor": 21, "patch": 0}}""")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "action=\"/designs/$ideaId/import/review\"")
        assertContains(body, "for=\"design-import-world\"")
        assertContains(body, "name=\"worldId\"")
        assertContains(body, "<option value=\"$worldId\"")
        assertContains(body, ">Review import<")
        assertContains(body, "Lists the worlds you run on 1.21 or later.")
    }

    @Test
    fun `a world on a version the design does not work in is not offered`() = testApplication {
        val tooOld = createWorld("Design page too old", "1.20.1")
        val ideaId = createIdea(user, range = """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.LowerBounded", "from": {"type": "app.mcorg.domain.model.minecraft.MinecraftVersion.Release", "major": 1, "minor": 21, "patch": 0}}""")

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("<option value=\"$tooOld\""), "a 1.20.1 world cannot take a 1.21+ design")
    }

    /** MCO-454, the canvas's R2: a line per range, the note, and the with-changes worlds listed and marked. */
    @Test
    fun `a range that needs changes reads as its own line, and its worlds are offered with a mark`() = testApplication {
        val current = createWorld("R2 current", "1.21.4")
        val older = createWorld("R2 older", "1.20.1")
        val range = DesignVersionsJson.encode(
            DesignVersions.Some(
                listOf(
                    VersionSpan(from = MinecraftVersion.Release(1, 21, 0)),
                    VersionSpan(from = MinecraftVersion.Release(1, 13, 0), to = MinecraftVersion.Release(1, 20, 6), withChanges = true),
                ),
                note = "Before 1.21 there is no crafter.",
            )
        )
        val ideaId = createIdea(user, range = range)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText().replace(Regex(""">\s+<"""), "><")

        assertContains(body, """<span class="design-facts__range">1.21 and later</span>""")
        assertContains(body, """<span class="design-facts__range design-facts__range--changes">1.13 to 1.20.6, with changes</span>""")
        assertContains(body, "Before 1.21 there is no crafter.")
        assertContains(body, "R2 current · 1.21.4<")
        assertContains(body, "R2 older · 1.20.1 · with changes<")
        assertContains(body, "Lists the worlds you run on 1.13 or later. A world marked “with changes” needs the changes described above.")
        assertContains(body, "<option value=\"$current\"")
    }

    /** MCO-484, D1: a Dupes row only when it dupes something. */
    @Test
    fun `the facts list says what a design dupes, and nothing when it dupes nothing`() = testApplication {
        val plain = createIdea(user)
        val duper = createIdea(user)
        markDupes(duper, tnt = true, blocks = true)

        val client = app()
        assertFalse(client.get("/designs/$plain") { addAuthCookie(this) }.bodyAsText().contains("<dt>Dupes</dt>"))
        assertContains(
            client.get("/designs/$duper") { addAuthCookie(this) }.bodyAsText().replace(Regex(""">\s+<"""), "><"),
            "<dt>Dupes</dt><dd>TNT and blocks</dd>",
        )
    }

    @Test
    fun `a player who runs no world is told so, not that the versions are wrong`() = testApplication {
        val ideaId = createIdea(user)
        val newcomer = createExtraUser()

        val body = app().get("/designs/$ideaId") { addAuthCookie(this, newcomer) }.bodyAsText()

        assertContains(body, "You don't run a world yet.")
        assertFalse(body.contains("None of the worlds you run"))
    }

    // --- Comments -------------------------------------------------------------------------------

    @Test
    fun `posting a comment updates the Comments count beside it`() = testApplication {
        val ideaId = createIdea(user)

        val response = app().post("/designs/$ideaId/comments") {
            addAuthCookie(this, createExtraUser())
            htmx()
            header(HttpHeaders.ContentType, ContentType.Application.FormUrlEncoded.toString())
            setBody("content=Built+it&rating=4")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "id=\"design-comments-count\"")
        assertContains(body, ">1 comment<")
    }

    // --- Makes and materials --------------------------------------------------------------------

    @Test
    fun `a design that makes nothing has no Makes section`() = testApplication {
        val ideaId = createIdea(user)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("id=\"design-makes\""))
    }

    @Test
    fun `a design with rates lists them per hour`() = testApplication {
        val ideaId = createIdea(user)
        addMode(ideaId, "Default", mapOf("minecraft:gravel" to 82901, "minecraft:blackstone" to 82712))

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "id=\"design-makes\"")
        assertContains(body, "82,901 / hour")
        assertFalse(body.contains(">Mode<"), "one mode is not a choice, so no Mode column")
    }

    @Test
    fun `a design with several modes gets a Mode column and the one-at-a-time hint`() = testApplication {
        val ideaId = createIdea(user)
        addMode(ideaId, "Cherry", mapOf("minecraft:cherry_log" to 71700), position = 0)
        addMode(ideaId, "Birch", mapOf("minecraft:birch_log" to 57700), position = 1)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, ">Mode<")
        assertContains(body, "2 modes")
        assertContains(body, "One mode runs at a time. Once built, the farm can supply any of them.")
    }

    @Test
    fun `what a design uses sits under Makes, and a blank rate reads not measured (MCO-452, U2)`() = testApplication {
        val ideaId = createIdea(user)
        addMode(ideaId, "Default", mapOf("minecraft:carrot" to 45910))
        addUse(ideaId, "Default", "minecraft:bone_meal", null)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "id=\"design-uses\"")
        assertContains(body, "not measured")
        assertFalse(body.contains(">Mode<"), "one mode is not a choice, so no Mode column")
        assertTrue(body.indexOf("id=\"design-makes\"") < body.indexOf("id=\"design-uses\""), "Uses comes right after Makes")
    }

    @Test
    fun `a use every mode shares is one row saying so, under a Mode column (MCO-452, U4)`() = testApplication {
        val ideaId = createIdea(user)
        listOf("Oak", "Birch", "Cherry").forEachIndexed { i, name ->
            // Not real log ids: the test database is shared, and a design of this user's making real oak
            // logs would answer FarmSuggestionIT's "nothing in the bank makes oak logs".
            addMode(ideaId, name, mapOf("minecraft:mco452_${name.lowercase()}_log" to 50000), position = i)
            addUse(ideaId, name, "minecraft:bone_meal", null)
        }

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()
        val uses = body.substringAfter("id=\"design-uses\"")

        assertContains(uses, "All 3 modes")
        assertContains(uses, ">Mode<")
        assertEquals(1, Regex("One mode runs at a time").findAll(body).count(), "the hint is said once")
        // It is about what the farm supplies, so it stays with Makes, above Uses.
        assertTrue(body.indexOf("One mode runs at a time") < body.indexOf("id=\"design-uses\""))
    }

    @Test
    fun `a design that uses nothing has no Uses section`() = testApplication {
        val ideaId = createIdea(user)
        addMode(ideaId, "Default", mapOf("minecraft:gravel" to 82901))

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains("id=\"design-uses\""))
    }

    @Test
    fun `materials sit in a closed disclosure with a summary`() = testApplication {
        val ideaId = createIdea(user)
        addMaterial(ideaId, "minecraft:hopper", 448)
        addMaterial(ideaId, "minecraft:white_concrete", 512)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        val details = Regex("<details[^>]*id=\"design-materials\"[^>]*>").find(body)?.value
        assertTrue(details != null, "materials should be a <details>")
        assertFalse(details.contains(" open"), "materials start closed")
        assertContains(body, "2 materials · 960 items")
    }

    // --- Delete ---------------------------------------------------------------------------------

    @Test
    fun `Delete design says what goes and that imported projects stay`() = testApplication {
        val ideaId = createIdea(user)
        addMaterial(ideaId, "minecraft:hopper", 448)
        addMode(ideaId, "Default", mapOf("minecraft:gravel" to 100))
        createProject(createWorld("Design page import target", "1.21.4"), ideaId)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Its 1 material and 1 output go with it. The 1 project imported from it stays in its world.")
    }

    // --- Make it private again ------------------------------------------------------------------

    @Test
    fun `the owner of a shared design can make it private again`() = testApplication {
        val ideaId = createIdea(user, visibility = "PUBLIC")
        val client = app()

        val page = client.get("/designs/$ideaId") { addAuthCookie(this) }.bodyAsText()
        assertContains(page, "hx-patch=\"/designs/$ideaId/private\"")

        val response = client.patch("/designs/$ideaId/private") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("PRIVATE", visibilityOf(ideaId))
        assertContains(response.bodyAsText(), "id=\"design-sharing\"")
    }

    @Test
    fun `another player cannot make someone else's design private`() = testApplication {
        val ideaId = createIdea(createExtraUser(), visibility = "PUBLIC")

        val response = app().patch("/designs/$ideaId/private") { addAuthCookie(this); htmx() }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("PUBLIC", visibilityOf(ideaId))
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

    private fun createWorld(name: String, version: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = name, description = "test", version = MinecraftVersion.fromString(version))
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int, ideaId: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, location_x, location_y, location_z, location_dimension, project_idea_id) " +
                    "VALUES ('Imported', ?, '', 0, 0, 0, 'OVERWORLD', ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, worldId)
                stmt.setInt(2, ideaId)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun addMaterial(ideaId: Int, itemId: String, quantity: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO idea_item_requirements (idea_id, item_id, quantity) VALUES (?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, itemId)
                stmt.setInt(3, quantity)
            }
        ).process(Unit)
    }

    private fun addMode(ideaId: Int, name: String, rates: Map<String, Int>, position: Int = 0) = runBlocking {
        val modeId = (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO idea_production_modes (idea_id, name, position) VALUES (?, ?, ?) RETURNING id"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, ideaId)
                stmt.setString(2, name)
                stmt.setInt(3, position)
            }
        ).process(Unit) as Result.Success).value
        rates.forEach { (itemId, rate) ->
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert("INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"),
                parameterSetter = { stmt, _ ->
                    stmt.setInt(1, modeId)
                    stmt.setString(2, itemId)
                    stmt.setInt(3, rate)
                }
            ).process(Unit)
        }
    }

    private fun addUse(ideaId: Int, modeName: String, itemId: String, rate: Int?) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO idea_production_uses (mode_id, item_id, rate_per_hour) " +
                    "SELECT id, ?, ? FROM idea_production_modes WHERE idea_id = ? AND name = ?"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, itemId)
                if (rate == null) stmt.setNull(2, java.sql.Types.INTEGER) else stmt.setInt(2, rate)
                stmt.setInt(3, ideaId)
                stmt.setString(4, modeName)
            }
        ).process(Unit)
    }

    private fun visibilityOf(ideaId: Int): String = runBlocking {
        (DatabaseSteps.query<Int, String>(
            sql = SafeSQL.select("SELECT visibility FROM ideas WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getString(1) },
        ).process(ideaId) as Result.Success).value
    }

    private fun markDupes(ideaId: Int, tnt: Boolean, blocks: Boolean) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE ideas SET dupes_tnt = ?, dupes_blocks = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setBoolean(1, tnt)
                stmt.setBoolean(2, blocks)
                stmt.setInt(3, ideaId)
            }
        ).process(Unit)
    }

    private fun createIdea(
        owner: TokenProfile,
        visibility: String = "PUBLIC",
        range: String = """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}""",
    ): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count, visibility
                ) VALUES (?, 'A design', ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0, ?)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, "Design for ${owner.id}")
                stmt.setString(2, IdeaCategory.FARM.name)
                stmt.setString(3, """{"name": "Mossbottom", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}""")
                stmt.setString(4, IdeaDifficulty.MID_GAME.name)
                stmt.setString(5, range)
                stmt.setInt(6, owner.id)
                stmt.setString(7, visibility)
            }
        ).process(Unit)
        (result as Result.Success).value
    }
}
