package app.mcorg.presentation.handler.world

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.handler.WorldHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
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

/**
 * The Worlds-page hero (MCO-468): the "Active projects" peek is a set of links straight
 * into each project, and the headline number is a per-state tally rather than a
 * completion percentage.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class WorldsPageHeroIT : WithUser() {

    // Every IT signs in as the same MinecraftProfile and the Testcontainer is shared across
    // classes without truncation between them, so /worlds otherwise lists every world an
    // earlier class left behind -- and the hero is whichever of those was opened last.
    @BeforeAll
    fun clearOtherClassesWorlds() = DatabaseTestExtension.cleanDatabase()

    @Test
    fun `each active-projects peek row links straight to its project`() = testApplication {
        val worldId = createWorld("Hero IT Peek World")
        val activeId = startProject(createProject(worldId, "Peek Active Project", state = "OPEN"))
        val pendingId = createProject(worldId, "Peek Pending Project", state = "OPEN")
        makeHero(worldId)

        installWorldRoutes()

        val body = getWorldsPage()

        assertContains(body, "Peek Active Project")
        assertContains(body, """href="/worlds/$worldId/projects/$activeId"""")
        assertContains(body, """href="/worlds/$worldId/projects/$pendingId"""")
    }

    @Test
    fun `hero counts projects by state, leaving shelved work out of the total`() = testApplication {
        val worldId = createWorld("Hero IT Tally World")
        startProject(createProject(worldId, "Tally Active", state = "OPEN"))
        createProject(worldId, "Tally Pending One", state = "OPEN")
        createProject(worldId, "Tally Pending Two", state = "OPEN")
        createProject(worldId, "Tally Done", state = "DONE")
        // Shelved: counted nowhere, so the parts still sum to the total.
        createProject(worldId, "Tally Cancelled", state = "SHELVED")
        createProject(worldId, "Tally Archived", state = "SHELVED")
        makeHero(worldId)

        installWorldRoutes()

        val body = getWorldsPage()

        assertEquals("1 in flight · 2 queued · 1 done of 4", tallyText(body))
    }

    @Test
    fun `hero shows no completion percentage or progress bar`() = testApplication {
        val worldId = createWorld("Hero IT No Percent World")
        createProject(worldId, "No Percent Project", state = "OPEN")
        makeHero(worldId)

        installWorldRoutes()

        val body = getWorldsPage()

        assertFalse(body.contains("progressbar"), "hero still renders a progress bar")
        assertFalse(body.contains("% overall"), "hero still renders a completion percentage")
    }

    @Test
    fun `hero offers a new-project nudge aimed at the pick-a-door menu`() = testApplication {
        val worldId = createWorld("Hero IT Nudge World")
        createProject(worldId, "Nudge Project", state = "OPEN")
        makeHero(worldId)

        installWorldRoutes()

        val body = getWorldsPage()

        assertContains(body, """href="/worlds/$worldId/roadmap#new"""")
        assertContains(body, "New project")
    }

    /**
     * Puts [worldId] in the hero slot. The page sorts `pinned DESC, last_opened_at DESC`, so a
     * pinned, just-opened world outranks anything an earlier test in this class left behind.
     */
    private fun makeHero(worldId: Int): Unit = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                "UPDATE world_members SET pinned = true, last_opened_at = now() WHERE world_id = ?"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, worldId) }
        ).process(Unit)
        Unit
    }

    /** The tally's own text, tags stripped and whitespace collapsed. */
    private fun tallyText(body: String): String {
        val start = body.indexOf("""<div class="world-tally">""")
        check(start >= 0) { "no .world-tally rendered on the worlds page" }
        val end = body.indexOf("</div>", start)
        return body.substring(start, end)
            .replace(Regex("<[^>]+>"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.getWorldsPage(): String {
        val response = client.get("/worlds") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, response.status)
        return response.bodyAsText()
    }

    private fun io.ktor.server.testing.ApplicationTestBuilder.installWorldRoutes() {
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
    }

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(
                name = name,
                description = "test",
                version = MinecraftVersion.fromString("1.21.4")
            )
        )
        (result as Result.Success).value
    }

    /** Anything done is what turns an open project from planned to building (MCO-579). */
    private fun startProject(projectId: Int): Int = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO action_task (project_id, name, completed) VALUES (?, 'Started', TRUE) RETURNING id"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) }
        ).process(Unit)
        projectId
    }

    private fun createProject(worldId: Int, name: String, state: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                        "VALUES (?, ?, '', 'IDEA', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
                stmt.setString(3, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }
}
