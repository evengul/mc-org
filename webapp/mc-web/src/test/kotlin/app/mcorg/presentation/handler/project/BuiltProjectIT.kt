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
import kotlin.test.assertTrue

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class BuiltProjectIT : WithUser() {

    private var worldId = 0
    private var doneEmptyId = 0
    private var doneFarmId = 0
    private var decommissionedId = 0
    private var nanoCropId = 0
    private var treeFarmId = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld()
        doneEmptyId = createProject(worldId, "DONE")
        doneFarmId = createProject(worldId, "DONE")
        addProduction(doneFarmId, "minecraft:stick", "Stick (Item)", 1580)
        decommissionedId = createProject(worldId, "DECOMMISSIONED")
        addProduction(decommissionedId, "minecraft:stick", "Stick (Item)", 1580)

        // MCO-452's two real cases: the Nano Crop Farm eats bone meal nobody has timed, and a
        // tree farm's modes each eat it.
        nanoCropId = createProject(worldId, "DONE")
        addProduction(nanoCropId, "minecraft:carrot", "Carrot", 45910)
        addUse(nanoCropId, null, "minecraft:bone_meal", "Bone Meal", null)
        treeFarmId = createProject(worldId, "DONE")
        val oak = addMode(treeFarmId, "Oak", 0)
        val birch = addMode(treeFarmId, "Birch", 1)
        addProduction(treeFarmId, "minecraft:oak_log", "Oak Log", 48000, oak)
        addProduction(treeFarmId, "minecraft:birch_log", "Birch Log", 57700, birch)
        addUse(treeFarmId, oak, "minecraft:bone_meal", "Bone Meal", 1800)
        addUse(treeFarmId, birch, "minecraft:bone_meal", "Bone Meal", 1800)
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
    fun `a farm that uses something lists it between Makes and Feeds, and says Seam plans none of it (MCO-452, U3)`() = testApplication {
        setupRoutes()

        val body = page(nanoCropId)

        val makes = body.indexOf("id=\"farm-makes\"")
        val uses = body.indexOf("id=\"farm-uses\"")
        val feeds = body.indexOf("id=\"farm-feeds\"")
        assertTrue(makes in 0 until uses && uses < feeds, "Uses sits between Makes and Feeds")
        assertContains(body, "not measured")
        assertContains(body, "Keep it stocked yourself. Seam doesn't add what a farm uses to any plan.")
        assertContains(body.substring(uses, feeds), "Edit what it uses")
        assertContains(body.substring(uses, feeds), "/productions/uses/panel")
        assertFalse(body.contains("+ What it uses"), "a farm with uses edits them from their own section")
        assertFalse(body.contains("Nothing asks for Bone Meal"), "Feeds lists what it makes, not what it uses")
    }

    @Test
    fun `a farm with modes reads Item, Mode, Rate in both tables, and a use every mode shares is one row (MCO-452)`() = testApplication {
        setupRoutes()

        val body = page(treeFarmId)

        val makes = body.substringAfter("id=\"farm-makes\"").substringBefore("</thead>")
        assertTrue(makes.indexOf(">Item<") < makes.indexOf(">Mode<") && makes.indexOf(">Mode<") < makes.indexOf(">Rate<"), makes)
        val uses = body.substringAfter("id=\"farm-uses\"").substringBefore("</table>")
        assertTrue(uses.indexOf(">Item<") < uses.indexOf(">Mode<") && uses.indexOf(">Mode<") < uses.indexOf(">Rate<"), uses)
        assertContains(uses, "All 2 modes")
        assertContains(uses, "1,800 / hour")
        assertEquals(1, Regex("<tr>").findAll(uses.substringAfter("<tbody")).count(), uses)
    }

    @Test
    fun `a farm that uses nothing has no Uses section`() = testApplication {
        setupRoutes()

        val body = page(doneFarmId)
        assertFalse(body.contains("id=\"farm-uses\""))
        // Without a section to carry it, the way to add uses sits beside "Edit what it makes".
        assertContains(body.substringAfter("id=\"farm-makes\"").substringBefore("</table>"), "+ What it uses")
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

        val nano = client.get("/worlds/$worldId/projects/$nanoCropId/detail-content") { addAuthCookie(this) }.bodyAsText()
        assertContains(nano, "id=\"farm-uses\"")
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
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES ('Built IT Project', ?, '', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, worldId)
                stmt.setString(2, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun addProduction(projectId: Int, itemId: String, name: String, rate: Int, modeId: Int? = null) = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO project_productions (project_id, item_id, name, rate_per_hour, mode_id) VALUES (?, ?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
                stmt.setInt(4, rate)
                if (modeId == null) stmt.setNull(5, java.sql.Types.INTEGER) else stmt.setInt(5, modeId)
            }
        ).process(Unit)
        check(result is Result.Success) { "production not inserted: $result" }
    }

    private fun addMode(projectId: Int, name: String, position: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO project_production_modes (project_id, name, position) VALUES (?, ?, ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, name)
                stmt.setInt(3, position)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun addUse(projectId: Int, modeId: Int?, itemId: String, name: String, rate: Int?) = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO project_production_uses (project_id, mode_id, item_id, name, rate_per_hour) VALUES (?, ?, ?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                if (modeId == null) stmt.setNull(2, java.sql.Types.INTEGER) else stmt.setInt(2, modeId)
                stmt.setString(3, itemId)
                stmt.setString(4, name)
                if (rate == null) stmt.setNull(5, java.sql.Types.INTEGER) else stmt.setInt(5, rate)
            }
        ).process(Unit)
        check(result is Result.Success) { "use not inserted: $result" }
    }
}
