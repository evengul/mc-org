package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.event.ProjectStatusChanged
import app.mcorg.event.actorDisplayName
import app.mcorg.test.RecordedEvents
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleGetProjectNameField
import app.mcorg.pipeline.project.handleGetProjectStateField
import app.mcorg.pipeline.project.handleUpdateProjectLocation
import app.mcorg.pipeline.project.handleUpdateProjectName
import app.mcorg.pipeline.project.handleUpdateProjectStateInline
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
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
import kotlin.test.assertNull

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ProjectMetaIT : WithUser() {

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld()
    }

    // ---- name -------------------------------------------------------------

    @Test
    fun `renaming a project succeeds and returns the name field`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/name") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=Cobblestone Generator")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "project-meta-name-$projectId")
        assertContains(body, "Cobblestone Generator")
        assertEquals("Cobblestone Generator", getName(projectId))
    }

    @Test
    fun `too short name returns a validation error`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/name") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=ab")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("Meta IT Project", getName(projectId))
    }

    @Test
    fun `non-member cannot rename a project`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)
        val outsider = createExtraUser("outsider-meta-name")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/name") {
            addAuthCookie(this, outsider)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("name=Hacked")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("Meta IT Project", getName(projectId))
    }

    @Test
    fun `name field edit mode renders an input`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = client.get("/worlds/$worldId/projects/$projectId/meta/name?mode=edit") {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "name=\"name\"")
        assertContains(body, "Meta IT Project")
    }

    // ---- location ---------------------------------------------------------

    @Test
    fun `setting location persists x and z and defaults y and dimension`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)
        assertNull(getLocationX(projectId)) // starts unset

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/location") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("x=100&z=-50")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "X: 100")
        assertContains(body, "Z: -50")
        assertEquals(100, getLocationX(projectId))
        assertEquals(-50, getLocationZ(projectId))
        assertEquals(0, getLocationY(projectId))
        assertEquals("OVERWORLD", getLocationDimension(projectId))
    }

    @Test
    fun `non-numeric coordinate returns a validation error`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/location") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("x=abc&z=10")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertNull(getLocationX(projectId))
    }

    @Test
    fun `non-member cannot set location`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)
        val outsider = createExtraUser("outsider-meta-loc")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/location") {
            addAuthCookie(this, outsider)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("x=1&z=1")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertNull(getLocationX(projectId))
    }

    // ---- state (inline editor) -------------------------------------------

    @Test
    fun `resuming a project via the meta editor succeeds`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, state = "PAUSED")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/state") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("state=OPEN")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "project-meta-state-$projectId")
        assertContains(body, "Planned")
        assertEquals("OPEN", getState(projectId))
    }

    @Test
    fun `a state change via the meta editor publishes exactly one ProjectStatusChanged (MCO-620)`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val projectId = createProject(worldId, state = "PAUSED")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/state") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("state=OPEN")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val published = RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }
        assertEquals(1, published.size, "events published for project $projectId: $published")
        val event = published.single()
        assertEquals(worldId, event.worldId)
        assertEquals(user.id, event.actorId)
        assertEquals(user.actorDisplayName(), event.actorName)
        assertEquals(ProjectState.PAUSED, event.previousState)
        assertEquals(ProjectState.OPEN, event.newState)
        assertEquals("Meta IT Project", event.projectName)
    }

    @Test
    fun `a refused state change publishes nothing`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val projectId = createProject(worldId, state = "PAUSED")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/state") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("state=DONE")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(emptyList(), RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId })
    }

    @Test
    fun `invalid state transition via the meta editor is rejected`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, state = "PAUSED")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/state") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("state=DONE")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("PAUSED", getState(projectId))
    }

    @Test
    fun `the state editor asks why only when decommissioning is an option`() = testApplication {
        setupRoutes()
        val done = createProject(worldId, state = "DONE")
        val pending = createProject(worldId, state = "OPEN")

        val doneForm = client.get("/worlds/$worldId/projects/$done/meta/state?mode=edit") {
            addAuthCookie(this)
        }.bodyAsText()
        val pendingForm = client.get("/worlds/$worldId/projects/$pending/meta/state?mode=edit") {
            addAuthCookie(this)
        }.bodyAsText()

        assertContains(doneForm, "value=\"DECOMMISSIONED\"")
        assertContains(doneForm, "name=\"reason\"")
        assertFalse(pendingForm.contains("name=\"reason\""), "a project that was never built cannot stop")
    }

    @Test
    fun `decommissioning via the meta editor shows why beside the badge`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, state = "DONE")

        val response = client.patch("/worlds/$worldId/projects/$projectId/meta/state") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("state=DECOMMISSIONED&reason=broken+since+1.21.4")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Decommissioned")
        assertContains(body, "project-meta-field__note")
        assertContains(body, "broken since 1.21.4")
        assertEquals("DECOMMISSIONED", getState(projectId))
    }

    // ---- routing ----------------------------------------------------------

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    route("/meta") {
                        get("/name") { call.handleGetProjectNameField() }
                        patch("/name") { call.handleUpdateProjectName() }
                        get("/state") { call.handleGetProjectStateField() }
                        patch("/state") { call.handleUpdateProjectStateInline() }
                        patch("/location") { call.handleUpdateProjectLocation() }
                    }
                }
            }
        }
    }

    // ---- fixtures ---------------------------------------------------------

    private fun createWorld(): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(
                name = "ProjectMeta IT World",
                description = "test",
                version = MinecraftVersion.fromString("1.21.4")
            )
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int, state: String = "OPEN"): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                        "VALUES ('Meta IT Project', ?, '', 'PLANNING', ?, NULL, NULL, NULL, NULL) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, worldId)
                stmt.setString(2, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun getName(projectId: Int): String =
        queryString(projectId, "SELECT name FROM projects WHERE id = ?", "name")!!
    private fun getState(projectId: Int): String =
        queryString(projectId, "SELECT state FROM projects WHERE id = ?", "state")!!
    private fun getLocationDimension(projectId: Int): String? =
        queryString(projectId, "SELECT location_dimension FROM projects WHERE id = ?", "location_dimension")
    private fun getLocationX(projectId: Int): Int? =
        queryInt(projectId, "SELECT location_x FROM projects WHERE id = ?", "location_x")
    private fun getLocationY(projectId: Int): Int? =
        queryInt(projectId, "SELECT location_y FROM projects WHERE id = ?", "location_y")
    private fun getLocationZ(projectId: Int): Int? =
        queryInt(projectId, "SELECT location_z FROM projects WHERE id = ?", "location_z")

    private fun queryString(projectId: Int, sql: String, column: String): String? = runBlocking {
        val result = DatabaseSteps.query<Unit, String?>(
            sql = SafeSQL.select(sql),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> rs.next(); rs.getString(column) }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun queryInt(projectId: Int, sql: String, column: String): Int? = runBlocking {
        val result = DatabaseSteps.query<Unit, Int?>(
            sql = SafeSQL.select(sql),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs ->
                rs.next()
                val value = rs.getInt(column)
                if (rs.wasNull()) null else value
            }
        ).process(Unit)
        (result as Result.Success).value
    }
}
