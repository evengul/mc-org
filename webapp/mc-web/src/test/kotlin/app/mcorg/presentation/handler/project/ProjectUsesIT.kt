package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import app.mcorg.pipeline.project.resources.handleDeleteProjectUse
import app.mcorg.pipeline.project.resources.handleGetUsesPanel
import app.mcorg.pipeline.project.resources.handleUpsertProjectUse
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.ProjectProductionUseParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Editing what a built farm uses (MCO-452): the "Edit what it uses" dialog's endpoints. A blank
 * rate stays NULL ("not measured"); a farm with modes files each use under one of its own modes,
 * like what it makes.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ProjectUsesIT : WithUser() {

    private val version = MinecraftVersion.Release(1, 52, 0)
    private val boneMeal = Item("minecraft:bone_meal", "Bone Meal")
    private val waterBucket = Item("minecraft:water_bucket", "Water Bucket")

    private var worldId = 0
    private var cropFarmId = 0
    private var treeFarmId = 0
    private var oakModeId = 0

    @BeforeAll
    fun setup() {
        val serverData = ServerData(version = version, items = listOf(boneMeal, waterBucket), sources = emptyList())
        assertIs<Result.Success<*>>(runBlocking { StoreMinecraftDataStep.process(serverData) })
        worldId = runBlocking {
            (CreateWorldStep(user).process(CreateWorldInput(name = "Uses IT World", description = "test", version = version)) as Result.Success).value
        }
        cropFarmId = createProject("Nano Crop Farm")
        treeFarmId = createProject("Tree Farm")
        oakModeId = insertMode(treeFarmId, "Oak")
    }

    @BeforeEach
    fun reset() = runBlocking {
        // Only this class's farms: the database is shared with every other IT class.
        DatabaseSteps.update<Unit>(
            SafeSQL.delete("DELETE FROM project_production_uses WHERE project_id IN (?, ?)"),
            { stmt, _ ->
                stmt.setInt(1, cropFarmId)
                stmt.setInt(2, treeFarmId)
            },
        ).process(Unit)
        Unit
    }

    @Test
    fun `a use added without a rate is stored as not measured, and the panel lists it`() = testApplication {
        setupRoutes()

        val response = post(cropFarmId, "itemId=${boneMeal.id}&ratePerHour=")

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(listOf(Triple(boneMeal.id, null as Int?, null as Int?)), uses(cropFarmId))
        val body = response.bodyAsText()
        assertContains(body, "Bone Meal")
        assertContains(body, "placeholder=\"Not measured\"")
        assertEquals("productionsChanged", response.headers["HX-Trigger"], "the built page behind the dialog refetches")
    }

    @Test
    fun `adding the same item again updates its rate rather than duplicating it`() = testApplication {
        setupRoutes()

        post(cropFarmId, "itemId=${boneMeal.id}&ratePerHour=")
        post(cropFarmId, "itemId=${boneMeal.id}&ratePerHour=1800")

        assertEquals(listOf(Triple(boneMeal.id, 1800 as Int?, null as Int?)), uses(cropFarmId))
    }

    @Test
    fun `a farm with modes files a use under the mode it names`() = testApplication {
        setupRoutes()

        val response = post(treeFarmId, "itemId=${boneMeal.id}&ratePerHour=1800&modeId=$oakModeId")

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertEquals(listOf(Triple(boneMeal.id, 1800 as Int?, oakModeId as Int?)), uses(treeFarmId))
    }

    @Test
    fun `a negative rate, an unknown item, or a farm with modes and no mode named are refused`() = testApplication {
        setupRoutes()

        assertEquals(HttpStatusCode.UnprocessableEntity, post(cropFarmId, "itemId=${boneMeal.id}&ratePerHour=-3").status)
        assertEquals(HttpStatusCode.UnprocessableEntity, post(cropFarmId, "itemId=minecraft:nope&ratePerHour=").status)
        assertEquals(HttpStatusCode.UnprocessableEntity, post(treeFarmId, "itemId=${boneMeal.id}&ratePerHour=").status)
        assertEquals(emptyList(), uses(cropFarmId) + uses(treeFarmId))
    }

    @Test
    fun `a use can be removed, and only from its own project`() = testApplication {
        setupRoutes()
        post(cropFarmId, "itemId=${boneMeal.id}&ratePerHour=")
        val useId = useId(cropFarmId)

        val foreign = client.delete("/worlds/$worldId/projects/$treeFarmId/productions/uses/$useId") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.NotFound, foreign.status)
        assertEquals(1, uses(cropFarmId).size)

        val removed = client.delete("/worlds/$worldId/projects/$cropFarmId/productions/uses/$useId") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, removed.status)
        assertEquals(emptyList(), uses(cropFarmId))
    }

    @Test
    fun `someone outside the world can neither open nor write the panel`() = testApplication {
        setupRoutes()
        val outsider = createExtraUser()

        val panel = client.get("/worlds/$worldId/projects/$cropFarmId/productions/uses/panel") { addAuthCookie(this, outsider) }
        val write = client.post("/worlds/$worldId/projects/$cropFarmId/productions/uses") {
            addAuthCookie(this, outsider)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=${boneMeal.id}&ratePerHour=")
        }

        assertEquals(HttpStatusCode.Forbidden, panel.status)
        assertEquals(HttpStatusCode.Forbidden, write.status)
        assertEquals(emptyList(), uses(cropFarmId))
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
                    route("/productions/uses") {
                        get("/panel") { call.handleGetUsesPanel() }
                        post { call.handleUpsertProjectUse() }
                        route("/{useId}") {
                            install(ProjectProductionUseParamPlugin)
                            delete { call.handleDeleteProjectUse() }
                        }
                    }
                }
            }
        }
    }

    private suspend fun ApplicationTestBuilder.post(projectId: Int, body: String) =
        client.post("/worlds/$worldId/projects/$projectId/productions/uses") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(body)
        }

    private fun createProject(name: String): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', 'DONE', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
            }
        ).process(Unit) as Result.Success).value
    }

    private fun insertMode(projectId: Int, name: String): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO project_production_modes (project_id, name, position) VALUES (?, ?, 0) RETURNING id"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, name)
            }
        ).process(Unit) as Result.Success).value
    }

    /** item id, rate (null when not measured), mode id (null without modes). */
    private fun uses(projectId: Int): List<Triple<String, Int?, Int?>> = runBlocking {
        (DatabaseSteps.query<Int, List<Triple<String, Int?, Int?>>>(
            sql = SafeSQL.select("SELECT item_id, rate_per_hour, mode_id FROM project_production_uses WHERE project_id = ? ORDER BY item_id"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs ->
                buildList {
                    while (rs.next()) {
                        val rate = rs.getInt("rate_per_hour").takeUnless { rs.wasNull() }
                        val mode = rs.getInt("mode_id").takeUnless { rs.wasNull() }
                        add(Triple(rs.getString("item_id"), rate, mode))
                    }
                }
            }
        ).process(projectId) as Result.Success).value
    }

    private fun useId(projectId: Int): Int = runBlocking {
        (DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT id FROM project_production_uses WHERE project_id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getInt("id") }
        ).process(projectId) as Result.Success).value
    }
}
