package app.mcorg.presentation.handler.project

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
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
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
        val tickedBody = ticked.bodyAsText()
        assertContains(tickedBody, "checklist__row--done")
        // MCO-817: the line and the heading's count, not the whole checklist.
        assertContains(tickedBody, "checklist-row-$ironId")
        assertContains(tickedBody, Regex("""<span id="checklist-ticked" hx-swap-oob="true">\d+ of \d+ ticked</span>"""))
        assertFalse(tickedBody.contains("project-content"), "not the whole checklist")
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

    @Test
    fun `a chest-tracked project refuses a tick with 409 and writes nothing`() = testApplication {
        setupRoutes()
        val tracked = createProject(worldId)
        createResource(tracked, "minecraft:iron_ingot", "Iron Ingot", 100)
        setStorageTracked(tracked)

        val response = client.patch(checklistUrl(tracked) + "/tick") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&ticked=true")
        }

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals(0, collectedOf("minecraft:iron_ingot", tracked))
    }

    @Test
    fun `a missing or blank itemId is a 400, a missing parameter`() = testApplication {
        setupRoutes()

        for (body in listOf("ticked=true", "itemId=&ticked=true", "itemId=%20%20&ticked=true")) {
            val response = client.patch(checklistUrl() + "/tick") {
                addAuthCookie(this)
                contentType(ContentType.Application.FormUrlEncoded)
                setBody(body)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
        }
    }

    @Test
    fun `an item that is a line only of another project is refused and nothing is written`() = testApplication {
        setupRoutes()
        val other = createProject(worldId)
        createResource(other, "minecraft:emerald", "Emerald", 10)

        val response = client.patch(checklistUrl() + "/tick") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:emerald&ticked=true")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertEquals(0, collectedOf("minecraft:emerald", projectId))
        assertEquals(0, collectedOf("minecraft:emerald", other))
    }

    @Test
    fun `a resource change without HX-Current-URL answers with the project page's fragment, not the checklist`() = testApplication {
        setupRoutes()
        val rg = createResource(projectId, "minecraft:sand", "Sand", 5)

        val response = client.patch("/worlds/$worldId/projects/$projectId/resources/gathering/$rg/ignore") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "id=\"project-content\"")
        assertFalse(body.contains("checklist__"), "the project page's own fragment")
        assertFalse(body.contains("Checklist</h1>"))

        client.patch("/worlds/$worldId/projects/$projectId/resources/gathering/$rg/ignore") { addAuthCookie(this) }
    }

    // -------------------------------------------------------------------------

    /** The real route tree, so the plugins on it (CountsFollowChestsPlugin among them) apply. */
    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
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
                "INSERT INTO projects (name, world_id, description, location_x, location_y, location_z, location_dimension) " +
                    "VALUES ('Checklist IT Project', ?, '', 0, 0, 0, 'OVERWORLD') RETURNING id"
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

    private fun setStorageTracked(projectId: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE projects SET storage_tracked = true WHERE id = ?"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) }
        ).process(Unit)
    }

    private fun collectedOf(itemId: String, project: Int = projectId): Int = runBlocking {
        val result = DatabaseSteps.query<Unit, Int>(
            sql = SafeSQL.select("SELECT COALESCE(SUM(collected), 0) AS c FROM resource_gathering_progress WHERE project_id = ? AND item_id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, project)
                stmt.setString(2, itemId)
            },
            resultMapper = { rs -> if (rs.next()) rs.getInt("c") else 0 }
        ).process(Unit)
        (result as Result.Success).value
    }
}
