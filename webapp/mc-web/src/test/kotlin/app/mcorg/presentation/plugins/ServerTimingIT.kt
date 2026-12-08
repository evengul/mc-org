package app.mcorg.presentation.plugins

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.handler.WorldHandler
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-635: the measured routes say what they cost in `Server-Timing`, counted from the database
 * layer and the planner rather than declared by each handler. Exact counts are not pinned here:
 * the param and role caches are shared across test classes, so a count depends on test order.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ServerTimingIT : WithUser() {

    private var worldId: Int = 0
    private var projectId: Int = 0
    private var taskId: Int = 0

    @BeforeAll
    fun setup() = runBlocking {
        worldId = (CreateWorldStep(user).process(
            CreateWorldInput(name = "Server timing IT", description = "", version = MinecraftVersion.fromString("1.21.4"))
        ) as Result.Success).value
        projectId = insertReturningId(
            "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                "VALUES ('Timed project', ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id",
            worldId,
        )
        insertReturningId(
            "INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, 'minecraft:iron_ingot', 'Iron Ingot', 10) RETURNING id",
            projectId,
        )
        taskId = insertReturningId(
            "INSERT INTO action_task (project_id, name, completed, position) VALUES (?, 'timed task', FALSE, 0) RETURNING id",
            projectId,
        )
    }

    @Test
    fun `the project page reports its statements, its derivation and its render`() = testApplication {
        val client = setupRoutes()

        val response = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val timing = timing(response)
        assertTrue(timing.statements > 0, "statements counted: ${timing.raw}")
        assertTrue(timing.derivations >= 1, "the page derives the plan: ${timing.raw}")
        assertTrue(timing.raw.contains("render;dur="), "render is marked: ${timing.raw}")
    }

    @Test
    fun `a mutation reports what it cost`() = testApplication {
        val client = setupRoutes()

        val response = client.patch("/worlds/$worldId/projects/$projectId/tasks/$taskId/complete") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(timing(response).statements > 0, "statements counted: ${timing(response).raw}")
    }

    @Test
    fun `the world list and the roadmap report too`() = testApplication {
        val client = setupRoutes()

        listOf("/worlds", "/worlds/$worldId/roadmap").forEach { path ->
            val response = client.get(path) { addAuthCookie(this) }
            assertEquals(HttpStatusCode.OK, response.status, path)
            assertTrue(timing(response).statements > 0, "$path: ${timing(response).raw}")
        }
    }

    @Test
    fun `a route that did not opt in sends no header`() = testApplication {
        val client = setupRoutes()

        val response = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.headers["Server-Timing"])
    }

    @Test
    fun `a caller the membership check refuses gets no header`() = testApplication {
        val client = setupRoutes()
        val outsider = createExtraUser()

        val response = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this, outsider) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertNull(response.headers["Server-Timing"])
    }

    @Test
    fun `the sign-in redirect for a signed-out caller carries no header`() = testApplication {
        val client = setupRoutes()

        val response = client.get("/worlds/$worldId/projects/$projectId")

        assertEquals(HttpStatusCode.Found, response.status)
        assertNull(response.headers["Server-Timing"])
    }

    private data class Timing(val raw: String, val statements: Int, val derivations: Int)

    private fun timing(response: HttpResponse): Timing {
        val raw = assertNotNull(response.headers["Server-Timing"], "no Server-Timing header")
        fun count(metric: String) = Regex("""$metric;dur=[\d.]+;desc="(\d+) """).find(raw)?.groupValues?.get(1)?.toInt()
            ?: error("no $metric count in $raw")
        return Timing(raw, count("db"), count("derive"))
    }

    private fun ApplicationTestBuilder.setupRoutes(): HttpClient {
        application { configureRequestCost() }
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
        return createClient { followRedirects = false }
    }

    private suspend fun insertReturningId(sql: String, parent: Int): Int =
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(sql),
            parameterSetter = { stmt, _ -> stmt.setInt(1, parent) },
        ).process(Unit) as Result.Success).value
}
