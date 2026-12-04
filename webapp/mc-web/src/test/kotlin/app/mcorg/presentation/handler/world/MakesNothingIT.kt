package app.mcorg.presentation.handler.world

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.Role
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
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * PRODUCING and DONE on the roadmap (MCO-727): every finished project that declares a production is
 * in PRODUCING, edge or no edge, and a finished project that declares nothing is in DONE, where the
 * player either adds what it makes or says it makes nothing.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class MakesNothingIT : WithUser() {

    /** Cobble Farm feeds Storage System; Ender Farm makes pearls nobody needs; Bamboo Build declares nothing. */
    private data class World(val id: Int, val cobble: Int, val ender: Int, val bamboo: Int)

    private fun world(name: String): World {
        val worldId = createWorld(name)
        val storage = createProject(worldId, "Storage System")
        val cobble = createProject(worldId, "Cobble Farm", state = "DONE")
        val ender = createProject(worldId, "Ender Farm", state = "DONE")
        val bamboo = createProject(worldId, "Bamboo Build", state = "DONE")
        createDemand(storage, "minecraft:cobblestone", "Cobblestone", 51_575)
        createProduction(cobble, "minecraft:cobblestone", "Cobblestone")
        createProduction(ender, "minecraft:ender_pearl", "Ender Pearl")
        return World(worldId, cobble, ender, bamboo)
    }

    // ---- the panels ----------------------------------------------------------------------------

    @Test
    fun `a finished project that declares a production is producing with or without an edge`() = testApplication {
        setupRoutes()
        val w = world("Panels World")

        val body = page(w.id)

        val producing = body.substringAfter("PRODUCING 2").substringBefore("rmg-section rmg-")
        assertContains(producing, "Cobble Farm")
        assertContains(producing, "Ender Farm")
        assertContains(producing, "supplies nothing right now")
        assertFalse(producing.contains("Bamboo Build"))

        val done = body.substringAfter("DONE 1").substringBefore("rmg-section rmg-")
        assertContains(done, "Bamboo Build")
        assertContains(done, "makes nothing Seam knows of")
        assertContains(done, "Add what it makes")
        assertContains(done, "It makes nothing")
        assertFalse(body.contains("declares no productions"), "no warning, amber or otherwise")

        deleteWorld(w.id)
    }

    @Test
    fun `adding a production moves a project from done to producing`() = testApplication {
        setupRoutes()
        val w = world("Move World")
        assertContains(page(w.id), "DONE 1")

        createProduction(w.bamboo, "minecraft:bamboo", "Bamboo")

        val body = page(w.id)
        assertFalse(body.contains("DONE 1"), "nothing is left in DONE")
        assertContains(body.substringAfter("PRODUCING 3").substringBefore("rmg-section rmg-"), "Bamboo Build")

        deleteWorld(w.id)
    }

    // ---- it makes nothing ----------------------------------------------------------------------

    @Test
    fun `it makes nothing is kept, and the row loses that action but keeps adding what it makes`() = testApplication {
        setupRoutes()
        val w = world("Kept World")

        val response = post(w.id, w.bamboo)
        assertEquals(HttpStatusCode.SeeOther, response.status)
        assertEquals("/worlds/${w.id}/roadmap", response.headers["Location"])
        assertTrue(makesNothing(w.bamboo))

        val done = page(w.id).substringAfter("DONE 1").substringBefore("rmg-section rmg-")
        assertContains(done, "Bamboo Build")
        assertContains(done, "makes nothing")
        assertFalse(done.contains("Seam knows of"))
        assertContains(done, "Add what it makes", message = "the way out of the answer stays")
        assertFalse(done.contains("It makes nothing"))

        deleteWorld(w.id)
    }

    @Test
    fun `a member cannot say a project makes nothing, and is not offered to`() = testApplication {
        setupRoutes()
        val w = world("Member World")
        val member = createExtraUser()
        addWorldMember(member.id, w.id, Role.MEMBER)

        val response = createClient { followRedirects = false }.post("/worlds/${w.id}/roadmap/makes-nothing") {
            addAuthCookie(this, member)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(Parameters.build { append("project", w.bamboo.toString()) }.formUrlEncode())
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertFalse(makesNothing(w.bamboo))
        val body = client.get("/worlds/${w.id}/roadmap") { addAuthCookie(this, member) }.bodyAsText()
        val done = body.substringAfter("DONE 1").substringBefore("rmg-section rmg-")
        assertContains(done, "makes nothing Seam knows of", message = "a member still sees the row")
        assertFalse(done.contains("It makes nothing"))

        deleteWorld(w.id)
    }

    @Test
    fun `only a finished project that declares nothing, in this world, can be marked`() = testApplication {
        setupRoutes()
        val w = world("Refusal World")
        val other = world("Someone Else's World")
        val pending = createProject(w.id, "Not Built Yet")

        // Not Done.
        assertEquals(HttpStatusCode.UnprocessableEntity, post(w.id, pending).status)
        // Declares a production.
        assertEquals(HttpStatusCode.UnprocessableEntity, post(w.id, w.ender).status)
        // Another world's project, through this world's route.
        assertEquals(HttpStatusCode.UnprocessableEntity, post(w.id, other.bamboo).status)

        assertFalse(makesNothing(pending))
        assertFalse(makesNothing(w.ender))
        assertFalse(makesNothing(other.bamboo))

        deleteWorld(w.id)
        deleteWorld(other.id)
    }

    @Test
    fun `a request without a signed-in user is sent to sign in and changes nothing`() = testApplication {
        setupRoutes()
        val w = world("Anonymous World")

        val response = createClient { followRedirects = false }.post("/worlds/${w.id}/roadmap/makes-nothing") {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(Parameters.build { append("project", w.bamboo.toString()) }.formUrlEncode())
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertFalse(makesNothing(w.bamboo))

        deleteWorld(w.id)
    }

    @Test
    fun `a missing or non-numeric project is refused as input, not as a crash`() = testApplication {
        setupRoutes()
        val w = world("Bad Input World")

        val missing = createClient { followRedirects = false }.post("/worlds/${w.id}/roadmap/makes-nothing") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("")
        }
        val garbage = createClient { followRedirects = false }.post("/worlds/${w.id}/roadmap/makes-nothing") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(Parameters.build { append("project", "bamboo") }.formUrlEncode())
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, missing.status)
        assertEquals(HttpStatusCode.UnprocessableEntity, garbage.status)
        assertFalse(makesNothing(w.bamboo))

        deleteWorld(w.id)
    }

    // ---- routing — the real WorldHandler ------------------------------------------------------

    /** The routing production builds, plugin chain included, not a copy of it. */
    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
    }

    private suspend fun ApplicationTestBuilder.page(worldId: Int): String =
        client.get("/worlds/$worldId/roadmap") { addAuthCookie(this) }.bodyAsText()

    private suspend fun ApplicationTestBuilder.post(worldId: Int, projectId: Int): HttpResponse =
        createClient { followRedirects = false }.post("/worlds/$worldId/roadmap/makes-nothing") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(Parameters.build { append("project", projectId.toString()) }.formUrlEncode())
        }

    // ---- fixtures ------------------------------------------------------------------------------

    private fun makesNothing(projectId: Int): Boolean = runBlocking {
        DatabaseSteps.query<Unit, Boolean>(
            sql = SafeSQL.select("SELECT makes_nothing FROM projects WHERE id = ?"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) }
        ).process(Unit).getOrNull()!!
    }

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = name, description = "test", version = MinecraftVersion.fromString("1.20.1"))
        )
        (result as Result.Success).value
    }

    private fun deleteWorld(worldId: Int) = runBlocking {
        DatabaseSteps.update<Int>(
            SafeSQL.delete("DELETE FROM world WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) }
        ).process(worldId)
    }

    private fun createProject(worldId: Int, name: String, state: String = "PENDING"): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', 'PLANNING', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
                stmt.setString(3, state)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    /** Seeded rather than derived, as [WorldRoadmapIT] does: there is no game graph here. */
    private fun createDemand(projectId: Int, itemId: String, name: String, quantity: Long) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                """
                INSERT INTO project_demand
                    (project_id, item_id, item_name, quantity, activity_group, node_status)
                VALUES (?, ?, ?, ?, 'GATHER', 'RAW_GATHER')
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
                stmt.setLong(4, quantity)
            }
        ).process(Unit)
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                """
                INSERT INTO project_demand_state (project_id, fingerprint)
                VALUES (?, 'seeded')
                ON CONFLICT (project_id) DO NOTHING
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) }
        ).process(Unit)
    }

    private fun createProduction(projectId: Int, itemId: String, name: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert(
                "INSERT INTO project_productions (project_id, item_id, name, rate_per_hour) VALUES (?, ?, ?, 0)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
            }
        ).process(Unit)
    }

    private fun setState(projectId: Int, state: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.update("UPDATE projects SET state = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, state)
                stmt.setInt(2, projectId)
            }
        ).process(Unit)
    }

    private fun addWorldMember(userId: Int, worldId: Int, role: Role) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, userId)
                stmt.setInt(2, worldId)
                stmt.setString(3, "member-$userId")
                stmt.setInt(4, role.level)
            }
        ).process(Unit)
    }
}
