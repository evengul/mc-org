package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.event.ProjectStatusChanged
import app.mcorg.event.wireName
import app.mcorg.test.RecordedEvents
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleDecommissionProject
import app.mcorg.pipeline.project.handleGetProjectSettings
import app.mcorg.pipeline.project.handlePauseProject
import app.mcorg.pipeline.project.handleShelveProject
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** MCO-732: Shelve and Decommission from project settings. */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ProjectSettingsStateIT : WithUser() {

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld()
    }

    // ---- the page ----------------------------------------------------------------------

    @Test
    fun `an active project offers Shelve and no Decommission, with no back link and no subtitle`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")

        val body = client.get("/worlds/$worldId/projects/$projectId/settings") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Settings IT Project settings")
        assertContains(body, ">Shelve project<")
        assertFalse(body.contains(">Decommission farm<"))
        assertFalse(body.contains("← Back"), "the breadcrumb and the header arrow are the way back")
        assertFalse(body.contains("page-heading__meta"), "no subtitle")
    }

    @Test
    fun `a Done farm offers Decommission and no Shelve`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")

        val body = client.get("/worlds/$worldId/projects/$projectId/settings") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, ">Decommission farm<")
        assertContains(body, "Why it stopped")
        assertFalse(body.contains(">Shelve project<"))
    }

    @Test
    fun `a shelved project offers neither`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("SHELVED")

        val body = client.get("/worlds/$worldId/projects/$projectId/settings") { addAuthCookie(this) }.bodyAsText()

        assertFalse(body.contains(">Shelve project<"))
        assertFalse(body.contains(">Decommission farm<"))
        assertContains(body, ">Delete project<")
    }

    // ---- Pause (moved here from the header after a mobile round) ------------------------

    @Test
    fun `an open project offers Pause, and a paused one does not`() = testApplication {
        val client = setupRoutes()
        val open = createProject("OPEN")
        val paused = createProject("PAUSED")

        val openBody = client.get("/worlds/$worldId/projects/$open/settings") { addAuthCookie(this) }.bodyAsText()
        assertContains(openBody, ">Pause project<")
        assertContains(openBody, "Next up and the roadmap skip it until you resume.")

        val pausedBody = client.get("/worlds/$worldId/projects/$paused/settings") { addAuthCookie(this) }.bodyAsText()
        assertFalse(pausedBody.contains(">Pause project<"))
    }

    @Test
    fun `pausing an open project pauses it, publishes one ProjectStatusChanged and goes to the project`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")
        RecordedEvents.start()

        val response = post(client, projectId, "pause", "")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("/worlds/$worldId/projects/$projectId", response.headers["HX-Redirect"])
        assertEquals("PAUSED", getState(projectId))
        val published = RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }
        assertEquals(1, published.size, "events: $published")
        assertEquals(ProjectState.PAUSED, published.single().newState)
    }

    @Test
    fun `only an open project can be paused`() = testApplication {
        val client = setupRoutes()
        for (state in listOf("PAUSED", "DONE", "SHELVED", "DECOMMISSIONED")) {
            val projectId = createProject(state)
            RecordedEvents.start()

            assertEquals(HttpStatusCode.UnprocessableEntity, post(client, projectId, "pause", "").status, state)
            assertEquals(state, getState(projectId))
            assertEquals(0, RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }.size, state)
        }
    }

    @Test
    fun `a non-member cannot pause`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")
        val outsider = createExtraUser("outsider-pause")

        val response = client.post("/worlds/$worldId/projects/$projectId/settings/pause") {
            addAuthCookie(this, outsider)
            header("HX-Request", "true")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("OPEN", getState(projectId))
    }

    // ---- Shelve ------------------------------------------------------------------------

    @Test
    fun `shelving an open project shelves it and goes back to the settings page`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")

        val response = post(client, projectId, "shelve", "")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("/worlds/$worldId/projects/$projectId/settings", response.headers["HX-Redirect"])
        assertEquals("SHELVED", getState(projectId))
    }

    @Test
    fun `shelving a Done farm shelves it, the same state as any other project`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")

        assertEquals(HttpStatusCode.OK, post(client, projectId, "shelve", "").status)
        assertEquals("SHELVED", getState(projectId))
    }

    @Test
    fun `shelving a project that is already shelved is refused and publishes nothing`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("SHELVED")
        RecordedEvents.start()

        val response = post(client, projectId, "shelve", "")

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("SHELVED", getState(projectId))
        assertEquals(0, RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }.size)
    }

    @Test
    fun `a decommissioned farm cannot be shelved from settings`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DECOMMISSIONED")

        assertEquals(HttpStatusCode.UnprocessableEntity, post(client, projectId, "shelve", "").status)
        assertEquals("DECOMMISSIONED", getState(projectId))

        val body = client.get("/worlds/$worldId/projects/$projectId/settings") { addAuthCookie(this) }.bodyAsText()
        assertFalse(body.contains(">Shelve project<"))
    }

    @Test
    fun `shelving publishes one ProjectStatusChanged`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")
        RecordedEvents.start()

        assertEquals(HttpStatusCode.OK, post(client, projectId, "shelve", "").status)

        val published = RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }
        assertEquals(1, published.size, "events: $published")
        assertEquals(ProjectState.OPEN, published.single().previousState)
        assertEquals(ProjectState.SHELVED, published.single().newState)
        // The webhook payload keeps its pre-MCO-579 spelling until the consumers are updated.
        assertEquals("ARCHIVED", published.single().newState.wireName())
    }

    @Test
    fun `a non-member cannot shelve`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")
        val outsider = createExtraUser("outsider-shelve")

        val response = client.post("/worlds/$worldId/projects/$projectId/settings/shelve") {
            addAuthCookie(this, outsider)
            header("HX-Request", "true")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("OPEN", getState(projectId))
    }

    // ---- Decommission ------------------------------------------------------------------

    @Test
    fun `decommissioning a Done farm stores the reason and the date`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")

        val response = post(client, projectId, "decommission", "reason=Griefed")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("DECOMMISSIONED", getState(projectId))
        assertEquals("Griefed", getString(projectId, "decommission_reason"))
        assertNotNull(getString(projectId, "decommissioned_at"))
    }

    @Test
    fun `decommissioning publishes one ProjectStatusChanged`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")
        RecordedEvents.start()

        assertEquals(HttpStatusCode.OK, post(client, projectId, "decommission", "reason=Griefed").status)

        val published = RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }
        assertEquals(1, published.size, "events: $published")
        assertEquals(ProjectState.DONE, published.single().previousState)
        assertEquals(ProjectState.DECOMMISSIONED, published.single().newState)
    }

    @Test
    fun `a reason over 200 characters is refused with a message on the reason field`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")

        val response = post(client, projectId, "decommission", "reason=${"x".repeat(201)}")

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "data-error-for='reason'")
        assertContains(response.bodyAsText(), "Keep the reason to 200 characters")
        assertEquals("DONE", getState(projectId))
    }

    @Test
    fun `the reason is optional`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")

        assertEquals(HttpStatusCode.OK, post(client, projectId, "decommission", "reason=").status)
        assertEquals("DECOMMISSIONED", getState(projectId))
        assertNull(getString(projectId, "decommission_reason"))
    }

    @Test
    fun `a project that is not Done cannot be decommissioned`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("OPEN")

        val response = post(client, projectId, "decommission", "reason=nope")

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("OPEN", getState(projectId))
        assertNull(getString(projectId, "decommission_reason"))
    }

    @Test
    fun `a non-member cannot decommission`() = testApplication {
        val client = setupRoutes()
        val projectId = createProject("DONE")
        val outsider = createExtraUser("outsider-decommission")

        val response = client.post("/worlds/$worldId/projects/$projectId/settings/decommission") {
            addAuthCookie(this, outsider)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("reason=x")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("DONE", getState(projectId))
    }

    // ---- fixtures ----------------------------------------------------------------------

    private suspend fun post(client: HttpClient, projectId: Int, action: String, form: String): HttpResponse =
        client.post("/worlds/$worldId/projects/$projectId/settings/$action") {
            addAuthCookie(this)
            header("HX-Request", "true")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(form)
        }

    private fun ApplicationTestBuilder.setupRoutes(): HttpClient {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    route("/settings") {
                        get { call.handleGetProjectSettings() }
                        post("/pause") { call.handlePauseProject() }
                        post("/shelve") { call.handleShelveProject() }
                        post("/decommission") { call.handleDecommissionProject() }
                    }
                }
            }
        }
        return createClient { followRedirects = false }
    }

    private fun createWorld(): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = "Settings State World", description = "", version = MinecraftVersion.fromString("1.21.4"))
        )
        (result as Result.Success).value
    }

    private fun createProject(state: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES ('Settings IT Project', ?, '', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, worldId)
                stmt.setString(2, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun getState(projectId: Int): String = getString(projectId, "state")!!

    private fun getString(projectId: Int, column: String): String? = runBlocking {
        val sql = when (column) {
            "state" -> SafeSQL.select("SELECT state::text FROM projects WHERE id = ?")
            "decommission_reason" -> SafeSQL.select("SELECT decommission_reason::text FROM projects WHERE id = ?")
            else -> SafeSQL.select("SELECT decommissioned_at::text FROM projects WHERE id = ?")
        }
        val result = DatabaseSteps.query<Unit, String?>(
            sql = sql,
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> rs.next(); rs.getString(1) }
        ).process(Unit)
        (result as Result.Success).value
    }
}
