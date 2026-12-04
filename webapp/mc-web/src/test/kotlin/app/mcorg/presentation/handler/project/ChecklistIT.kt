package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleGetChecklist
import app.mcorg.pipeline.project.handleTickChecklistLine
import app.mcorg.pipeline.resources.handleToggleResourceGatheringIgnored
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.ResourceGatheringIdParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.get
import io.ktor.client.request.header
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

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ChecklistIT : WithUser() {

    private var worldId = 0
    private var projectId = 0
    private var ironId = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld()
        projectId = createProject(worldId)
        ironId = createResource(projectId, "minecraft:iron_ingot", "Iron Ingot", 100)
    }

    private fun checklistUrl(p: Int = projectId) = "/worlds/$worldId/projects/$p/checklist"

    @Test
    fun `the page renders the h1, the meta line and the list`() = testApplication {
        setupRoutes()

        val response = client.get(checklistUrl()) { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, ">Checklist</h1>")
        assertContains(body, "ticked")
        assertContains(body, "checklist-row-$ironId")
        assertContains(body, "Edit resources")
    }

    @Test
    fun `edit mode renders the add form and the resource table`() = testApplication {
        setupRoutes()

        val body = client.get(checklistUrl() + "?edit=1") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "Done editing")
        assertContains(body, "plan-add-resource-form")
        assertContains(body, "plan-row-$ironId")
    }

    @Test
    fun `an htmx request gets the swap target only`() = testApplication {
        setupRoutes()

        val body = client.get(checklistUrl()) {
            addAuthCookie(this)
            header("HX-Request", "true")
        }.bodyAsText()

        assertContains(body, "id=\"project-content\"")
        assertFalse(body.contains("<html"), "a fragment, not the page")
    }

    @Test
    fun `a non-member is refused`() = testApplication {
        setupRoutes()
        val outsider = createExtraUser()

        val response = client.get(checklistUrl()) { addAuthCookie(this, outsider) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `an unknown project is a 404`() = testApplication {
        setupRoutes()

        val response = client.get(checklistUrl(p = 999_999)) { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `ticking marks the line gathered and unticking reopens it`() = testApplication {
        setupRoutes()

        val ticked = client.patch(checklistUrl() + "/tick") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&ticked=true")
        }
        assertEquals(HttpStatusCode.OK, ticked.status)
        assertContains(ticked.bodyAsText(), "checklist__row--done")
        assertEquals(100, collectedOf("minecraft:iron_ingot"))

        val unticked = client.patch(checklistUrl() + "/tick") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot")
        }
        assertEquals(HttpStatusCode.OK, unticked.status)
        assertFalse(unticked.bodyAsText().contains("checklist__row--done"))
        assertEquals(0, collectedOf("minecraft:iron_ingot"))
    }

    @Test
    fun `ticking an item that is not a line is refused`() = testApplication {
        setupRoutes()

        val response = client.patch(checklistUrl() + "/tick") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:diamond&ticked=true")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    }

    @Test
    fun `a non-member cannot tick`() = testApplication {
        setupRoutes()
        val outsider = createExtraUser()

        val response = client.patch(checklistUrl() + "/tick") {
            addAuthCookie(this, outsider)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&ticked=true")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `ignoring from edit mode answers with the checklist and drops the line from the list`() = testApplication {
        setupRoutes()
        val rg = createResource(projectId, "minecraft:glass", "Glass", 5)

        val response = client.patch("/worlds/$worldId/projects/$projectId/resources/gathering/$rg/ignore") {
            addAuthCookie(this)
            header("HX-Current-URL", "http://localhost" + checklistUrl() + "?edit=1")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "checklist--editing")
        assertContains(body, "plan-ignored-row-$rg")

        // And back, so the other tests keep their list.
        client.patch("/worlds/$worldId/projects/$projectId/resources/gathering/$rg/ignore") {
            addAuthCookie(this)
            header("HX-Current-URL", "http://localhost" + checklistUrl() + "?edit=1")
        }
    }

    // -------------------------------------------------------------------------

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    route("/checklist") {
                        get { call.handleGetChecklist() }
                        patch("/tick") { call.handleTickChecklistLine() }
                    }
                    route("/resources/gathering/{resourceGatheringId}") {
                        install(ResourceGatheringIdParamPlugin)
                        patch("/ignore") { call.handleToggleResourceGatheringIgnored() }
                    }
                }
            }
        }
    }

    private fun createWorld(): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = "Checklist IT World", description = "test", version = MinecraftVersion.fromString("1.21.4"))
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, location_x, location_y, location_z, location_dimension) " +
                    "VALUES ('Checklist IT Project', ?, '', 'PLANNING', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, worldId) }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createResource(projectId: Int, itemId: String, name: String, required: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
                stmt.setInt(4, required)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun collectedOf(itemId: String): Int = runBlocking {
        val result = DatabaseSteps.query<Unit, Int>(
            sql = SafeSQL.select("SELECT COALESCE(SUM(collected), 0) AS c FROM resource_gathering_progress WHERE project_id = ? AND item_id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
            },
            resultMapper = { rs -> if (rs.next()) rs.getInt("c") else 0 }
        ).process(Unit)
        (result as Result.Success).value
    }
}
