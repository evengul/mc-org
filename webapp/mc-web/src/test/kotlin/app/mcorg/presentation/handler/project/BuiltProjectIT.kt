package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleGetDetailContent
import app.mcorg.pipeline.project.handleGetProject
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
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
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
class BuiltProjectIT : WithUser() {

    private var worldId = 0
    private var doneEmptyId = 0
    private var doneFarmId = 0
    private var decommissionedId = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld()
        doneEmptyId = createProject(worldId, "DONE")
        doneFarmId = createProject(worldId, "DONE")
        addProduction(doneFarmId, "minecraft:stick", "Stick (Item)", 1580)
        decommissionedId = createProject(worldId, "DECOMMISSIONED")
        addProduction(decommissionedId, "minecraft:stick", "Stick (Item)", 1580)
    }

    private suspend fun ApplicationTestBuilder.page(id: Int): String {
        val response = client.get("/worlds/$worldId/projects/$id") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, response.status)
        return response.bodyAsText()
    }

    @Test
    fun `a done project with nothing listed shows no plan and no Tasks section`() = testApplication {
        setupRoutes()

        val body = page(doneEmptyId)

        assertContains(body, "Nothing is listed as made here")
        assertContains(body, "+ Add what it makes")
        assertContains(body, "+ Add a task")
        assertFalse(body.contains("No gathering plan yet"))
        assertFalse(body.contains("Tasks ·"))
    }

    @Test
    fun `a done farm shows MAKES and a line for what nothing asks for`() = testApplication {
        setupRoutes()

        val body = page(doneFarmId)

        assertContains(body, "Edit what it makes")
        assertContains(body, "1,580 / hour")
        assertContains(body, "Nothing asks for Stick.")
        assertFalse(body.contains("No gathering plan yet"))
    }

    @Test
    fun `a decommissioned project shows what it made, not an empty plan`() = testApplication {
        setupRoutes()

        val body = page(decommissionedId)

        assertContains(body, "made-record")
        assertContains(body, "None of this supplies other plans now.")
        assertFalse(body.contains("No gathering plan yet"))
    }

    @Test
    fun `the detail-content fragment of a built project is the built page too`() = testApplication {
        setupRoutes()

        val body = client.get("/worlds/$worldId/projects/$doneFarmId/detail-content") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "1,580 / hour")
        assertFalse(body.contains("No gathering plan yet"))
    }

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    get { call.handleGetProject() }
                    get("/detail-content") { call.handleGetDetailContent() }
                }
            }
        }
    }

    private fun createWorld(): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = "Built IT World", description = "test", version = MinecraftVersion.fromString("1.21.4"))
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int, state: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES ('Built IT Project', ?, '', 'COMPLETED', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, worldId)
                stmt.setString(2, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun addProduction(projectId: Int, itemId: String, name: String, rate: Int) = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO project_productions (project_id, item_id, name, rate_per_hour) VALUES (?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
                stmt.setInt(4, rate)
            }
        ).process(Unit)
        check(result is Result.Success) { "production not inserted: $result" }
    }
}
