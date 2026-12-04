package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.event.ProjectStatusChanged
import app.mcorg.event.actorDisplayName
import app.mcorg.test.RecordedEvents
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleUpdateProjectDetails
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
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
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
import kotlin.test.assertEquals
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

    // ---- name and location: one form ---------------------------------------

    private suspend fun ApplicationTestBuilder.patchDetails(projectId: Int, body: String, who: app.mcorg.domain.model.user.TokenProfile = user) =
        client.patch("/worlds/$worldId/projects/$projectId/meta") {
            addAuthCookie(this, who)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(body)
        }

    @Test
    fun `name and location save from one form and the page refreshes`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)
        assertNull(getLocationX(projectId)) // starts unset

        val response = patchDetails(projectId, "name=Cobblestone+Generator&x=100&z=-50")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("true", response.headers["HX-Refresh"])
        assertEquals("Cobblestone Generator", getName(projectId))
        assertEquals(100, getLocationX(projectId))
        assertEquals(-50, getLocationZ(projectId))
        assertEquals(0, getLocationY(projectId))
        assertEquals("OVERWORLD", getLocationDimension(projectId))
    }

    @Test
    fun `a blank location leaves the location as it is`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)
        patchDetails(projectId, "name=First+name&x=5&z=6")

        val response = patchDetails(projectId, "name=Second+name&x=&z=")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("Second name", getName(projectId))
        assertEquals(5, getLocationX(projectId))
    }

    @Test
    fun `a too short name is refused and the location is not saved either`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = patchDetails(projectId, "name=ab&x=1&z=2")

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("Meta IT Project", getName(projectId))
        assertNull(getLocationX(projectId))
    }

    @Test
    fun `a bad coordinate is refused and the new name is not saved either`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = patchDetails(projectId, "name=A+fine+name&x=abc&z=10")

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals("Meta IT Project", getName(projectId))
        assertNull(getLocationX(projectId))
    }

    @Test
    fun `one coordinate without the other is refused`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)

        val response = patchDetails(projectId, "name=A+fine+name&x=10&z=")

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertNull(getLocationX(projectId))
    }

    @Test
    fun `a non-member cannot edit name or location`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId)
        val outsider = createExtraUser("outsider-meta-details")

        val response = patchDetails(projectId, "name=Hacked&x=1&z=1", outsider)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("Meta IT Project", getName(projectId))
        assertNull(getLocationX(projectId))
    }

    // ---- the header's state buttons ----------------------------------------

    private suspend fun ApplicationTestBuilder.patchState(
        projectId: Int,
        body: String,
        who: app.mcorg.domain.model.user.TokenProfile = user,
    ) = client.patch("/worlds/$worldId/projects/$projectId/meta/state") {
        addAuthCookie(this, who)
        contentType(ContentType.Application.FormUrlEncoded)
        setBody(body)
    }

    /** Pause, Resume, Mark done, Reopen, Back in use and Take off the shelf: each changes the state and publishes once (MCO-620). */
    @Test
    fun `each header button changes the state and publishes exactly one ProjectStatusChanged`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val cases = listOf(
            Triple("Pause", "OPEN", "PAUSED"),
            Triple("Resume", "PAUSED", "OPEN"),
            Triple("Mark done", "OPEN", "DONE"),
            Triple("Reopen", "DONE", "OPEN"),
            Triple("Back in use", "DECOMMISSIONED", "DONE"),
            Triple("Take off the shelf", "SHELVED", "OPEN"),
        )
        cases.forEach { (button, from, to) ->
            val projectId = createProject(worldId, state = from)

            val response = patchState(projectId, "state=$to&refresh=true")

            assertEquals(HttpStatusCode.OK, response.status, button)
            assertEquals("true", response.headers["HX-Refresh"], button)
            assertEquals(to, getState(projectId), button)
            val published = RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId }
            assertEquals(1, published.size, "$button published: $published")
            val event = published.single()
            assertEquals(worldId, event.worldId)
            assertEquals(user.id, event.actorId)
            assertEquals(user.actorDisplayName(), event.actorName)
            assertEquals(ProjectState.valueOf(from), event.previousState, button)
            assertEquals(ProjectState.valueOf(to), event.newState, button)
            assertEquals("Meta IT Project", event.projectName)
        }
    }

    @Test
    fun `a transition the state does not allow is refused and publishes nothing`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val paused = createProject(worldId, state = "PAUSED")
        val shelved = createProject(worldId, state = "SHELVED")

        val finishPaused = patchState(paused, "state=DONE")
        val pauseShelved = patchState(shelved, "state=PAUSED")

        assertEquals(HttpStatusCode.UnprocessableEntity, finishPaused.status)
        assertEquals(HttpStatusCode.UnprocessableEntity, pauseShelved.status)
        assertEquals("PAUSED", getState(paused))
        assertEquals("SHELVED", getState(shelved))
        assertEquals(emptyList(), RecordedEvents.of<ProjectStatusChanged> { it.projectId == paused || it.projectId == shelved })
    }

    @Test
    fun `a non-member cannot change the state`() = testApplication {
        setupRoutes()
        RecordedEvents.start()
        val projectId = createProject(worldId, state = "OPEN")
        val outsider = createExtraUser("outsider-meta-state")

        val response = patchState(projectId, "state=PAUSED", outsider)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("OPEN", getState(projectId))
        assertEquals(emptyList(), RecordedEvents.of<ProjectStatusChanged> { it.projectId == projectId })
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
                        patch { call.handleUpdateProjectDetails() }
                        patch("/state") { call.handleUpdateProjectStateInline() }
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
