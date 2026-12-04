package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.resources.handleDeleteResourceGatheringItem
import app.mcorg.pipeline.resources.handleRestoreResourceGatheringItem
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
import app.mcorg.test.sendUndo
import app.mcorg.test.undoRequest
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.fail

/**
 * MCO-615, tier 3: removing a target asks nothing and answers with an undo toast; the toast's
 * button POSTs the row as it was to `/resources/gathering/restore`.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class RestoreResourceGatheringItemIT : WithUser() {

    private val version = "1.21.4"
    private var worldId = 0
    private var supplierId = 0
    private var otherWorldProjectId = 0

    /** Everything a player can set on a target, and what an undo has to bring back. */
    private data class Row(
        val itemId: String,
        val name: String,
        val required: Int,
        val ignored: Boolean,
        val sourceType: String?,
        val solvedBy: Int?,
    )

    @BeforeAll
    fun setup() {
        seedItem("minecraft:iron_ingot", "Iron Ingot")
        seedItem("minecraft:oak_log", "Oak Log")
        worldId = createWorld("Restore IT World")
        supplierId = createProject(worldId, "Iron Farm")
        otherWorldProjectId = createProject(createWorld("Restore IT Other World"), "Elsewhere")
    }

    @Test
    fun `removing a linked, ignored target and pressing undo restores every field`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, "Linked build")
        val id = createResource(projectId, "minecraft:iron_ingot", "Iron Ingot", 640, ignored = true, sourceType = "project", solvedBy = supplierId)
        val before = rows(projectId)

        val removed = client.delete("/worlds/$worldId/projects/$projectId/resources/gathering/$id?context=plan") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, removed.status)
        assertEquals(emptyList(), rows(projectId))

        val undo = undoRequest(removed.bodyAsText())
        assertEquals("undo-resource-$id", undo.toastId)
        assertEquals("#project-content", undo.target)

        assertEquals(HttpStatusCode.OK, client.sendUndo(undo) { addAuthCookie(this) }.status)
        assertEquals(before, rows(projectId))
    }

    @Test
    fun `a manual target comes back manual`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, "Manual build")
        val id = createResource(projectId, "minecraft:oak_log", "Oak Log", 64, sourceType = "manual")
        val before = rows(projectId)

        val removed = client.delete("/worlds/$worldId/projects/$projectId/resources/gathering/$id?context=plan") { addAuthCookie(this) }
        client.sendUndo(undoRequest(removed.bodyAsText())) { addAuthCookie(this) }

        assertEquals(before, rows(projectId))
    }

    @Test
    fun `an undo after the item was added again is refused rather than doubled`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, "Re-added build")
        val id = createResource(projectId, "minecraft:oak_log", "Oak Log", 64)

        val removed = client.delete("/worlds/$worldId/projects/$projectId/resources/gathering/$id?context=plan") { addAuthCookie(this) }
        createResource(projectId, "minecraft:oak_log", "Oak Log", 10)

        val undone = client.sendUndo(undoRequest(removed.bodyAsText())) { addAuthCookie(this) }
        assertNotEquals(HttpStatusCode.OK, undone.status)
        assertEquals(1, rows(projectId).size)
    }

    @Test
    fun `two undos of one removal sent together restore it once`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, "Double-click build")
        val id = createResource(projectId, "minecraft:oak_log", "Oak Log", 64)

        val removed = client.delete("/worlds/$worldId/projects/$projectId/resources/gathering/$id?context=plan") { addAuthCookie(this) }
        val undo = undoRequest(removed.bodyAsText())
        coroutineScope {
            (1..4).map { async { client.sendUndo(undo) { addAuthCookie(this) } } }.awaitAll()
        }

        assertEquals(1, rows(projectId).size)
    }

    @Test
    fun `restore validates what the client sent like a new target`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, "Validation build")
        val url = "/worlds/$worldId/projects/$projectId/resources/gathering/restore"

        val unknownItem = restore(url, listOf("requiredItemId" to "minecraft:not_an_item", "requiredAmount" to "5"))
        val zeroAmount = restore(url, listOf("requiredItemId" to "minecraft:oak_log", "requiredAmount" to "0"))
        val foreignProject = restore(
            url,
            listOf("requiredItemId" to "minecraft:oak_log", "requiredAmount" to "5", "type" to "project", "projectId" to "$otherWorldProjectId"),
        )

        listOf(unknownItem, zeroAmount, foreignProject).forEach { assertEquals(HttpStatusCode.UnprocessableEntity, it) }
        assertEquals(emptyList(), rows(projectId))
    }

    @Test
    fun `someone outside the world cannot restore into it`() = testApplication {
        setupRoutes()
        val projectId = createProject(worldId, "Guarded build")
        val stranger = createExtraUser("restore-stranger")

        val response = client.post("/worlds/$worldId/projects/$projectId/resources/gathering/restore") {
            addAuthCookie(this, stranger)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(listOf("requiredItemId" to "minecraft:oak_log", "requiredAmount" to "5").formUrlEncode())
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(emptyList(), rows(projectId))
    }

    private suspend fun ApplicationTestBuilder.restore(url: String, params: List<Pair<String, String>>): HttpStatusCode =
        client.post(url) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(params.formUrlEncode())
        }.status

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    route("/resources/gathering") {
                        post("/restore") { call.handleRestoreResourceGatheringItem() }
                        route("/{resourceGatheringId}") {
                            install(ResourceGatheringIdParamPlugin)
                            delete { call.handleDeleteResourceGatheringItem() }
                        }
                    }
                }
            }
        }
    }

    private fun rows(projectId: Int): List<Row> = runBlocking {
        val result = DatabaseSteps.query<Int, List<Row>>(
            sql = SafeSQL.select(
                "SELECT item_id, name, required, ignored, source_type, solved_by_project_id FROM resource_gathering WHERE project_id = ? ORDER BY item_id"
            ),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { rs ->
                buildList {
                    while (rs.next()) add(
                        Row(
                            itemId = rs.getString("item_id"),
                            name = rs.getString("name"),
                            required = rs.getInt("required"),
                            ignored = rs.getBoolean("ignored"),
                            sourceType = rs.getString("source_type"),
                            solvedBy = rs.getInt("solved_by_project_id").takeUnless { rs.wasNull() },
                        )
                    )
                }
            },
        ).process(projectId)
        (result as Result.Success).value
    }

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = name, description = "test", version = MinecraftVersion.fromString(version))
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int, name: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, type, stage, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', 'BUILDING', 'PLANNING', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { st, _ ->
                st.setString(1, name)
                st.setInt(2, worldId)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createResource(
        projectId: Int,
        itemId: String,
        name: String,
        required: Int,
        ignored: Boolean = false,
        sourceType: String? = null,
        solvedBy: Int? = null,
    ): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering (project_id, item_id, name, required, ignored, source_type, solved_by_project_id) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, projectId)
                st.setString(2, itemId)
                st.setString(3, name)
                st.setInt(4, required)
                st.setBoolean(5, ignored)
                st.setString(6, sourceType)
                if (solvedBy == null) st.setNull(7, java.sql.Types.INTEGER) else st.setInt(7, solvedBy)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    /** Checked: `minecraft_items.version` is a FK onto `minecraft_version`, and a swallowed seed failure reads as a 422. */
    private fun seedItem(itemId: String, name: String) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING"),
            parameterSetter = { st, _ -> st.setString(1, version) }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed version $version: ${it.error}") }
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name) VALUES (?, ?, ?) ON CONFLICT (version, item_id) DO NOTHING"
            ),
            parameterSetter = { st, _ ->
                st.setString(1, version)
                st.setString(2, itemId)
                st.setString(3, name)
            }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed $itemId: ${it.error}") }
    }
}
