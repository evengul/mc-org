package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleGetDetailContent
import app.mcorg.pipeline.project.handleGetProject
import app.mcorg.pipeline.resources.handleUpdatePlanProgress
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
import kotlin.test.fail

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class GatheringPlannerIT : WithUser() {

    private var worldId: Int = 0
    private var projectId: Int = 0
    private var resourceGatheringId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld()
        projectId = createProject(worldId)
        resourceGatheringId = createResourceGathering(projectId, required = 10)
    }

    // -------------------------------------------------------------------------
    // Lens navigation
    // -------------------------------------------------------------------------

    @Test
    fun `GET project detail shows the planner with no lens pills`() = testApplication {
        setupRoutes()

        val response = client.get("/worlds/$worldId/projects/$projectId") {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // Unified surface: definition table always rendered
        assertContains(body, "plan-resource-table")
        // The pills are gone (MCO-481): two of the three were "coming soon" stubs, so the
        // strip was a level of navigation carrying one real destination.
        assertFalse(body.contains("lens=next"), "the Next up pill is a widget now")
        assertFalse(body.contains("lens=sessions"), "Sessions is unbuilt, not advertised")
        // No old toggle
        assertFalse(body.contains("toggle__btn"))
    }

    @Test
    fun `GET detail-content with lens=list returns list lens`() = testApplication {
        setupRoutes()

        val response = client.get(
            "/worlds/$worldId/projects/$projectId/detail-content?lens=list"
        ) {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "plan-resource-table")
    }

    @Test
    fun `GET detail-content by a non-member of the world returns 403`() = testApplication {
        setupRoutes()
        val nonMember = createExtraUser()

        val response = client.get(
            "/worlds/$worldId/projects/$projectId/detail-content?lens=list"
        ) {
            addAuthCookie(this, nonMember)
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `list lens renders the resolution toggle and both resolution views (MCO-226)`() = testApplication {
        setupRoutes()

        val response = client.get(
            "/worlds/$worldId/projects/$projectId/detail-content?lens=list"
        ) {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "list-resolution")
        assertContains(body, "What I need")
        // Both resolution view containers are present (toggled client-side)
        assertContains(body, "id=\"list-targets-view\"")
        assertContains(body, "id=\"list-breakdown-view\"")
        // The work list is the default, so the server hides the targets view and not the other way
        // round — the reverse made the page open on the wrong list until plan-view.js ran.
        assertContains(body, "class=\"list-resolution-view list-resolution-view--hidden\" id=\"list-targets-view\"")
        assertContains(body, "class=\"list-resolution-view\" id=\"list-breakdown-view\"")
    }

    @Test
    fun `targets table no longer renders the stale Source column (MCO-244 #4)`() = testApplication {
        setupRoutes()

        val response = client.get(
            "/worlds/$worldId/projects/$projectId/detail-content?lens=list"
        ) {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // The defined target still renders in the table...
        assertContains(body, "plan-row-$resourceGatheringId")
        // ...but the stale Source column (header + per-row badge) is gone.
        assertFalse(body.contains("plan-resource-table__col-source"))
        assertFalse(body.contains("plan-resource-table__source-badge"))
    }

    /**
     * A bookmark or an old pushed URL can still carry a retired lens. It has to render the
     * planner rather than 404 or a stub — the parameter is simply not read any more (MCO-481).
     */
    @Test
    fun `a retired lens parameter is inert`() = testApplication {
        setupRoutes()

        for (lens in listOf("next", "sessions")) {
            val response = client.get(
                "/worlds/$worldId/projects/$projectId/detail-content?lens=$lens"
            ) {
                addAuthCookie(this)
            }

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertContains(body, "plan-resource-table")
            assertFalse(body.contains("coming soon"), "the stub is gone, not resurrected")
        }
    }

    @Test
    fun `GET detail-content with old view=plan param maps to list lens`() = testApplication {
        setupRoutes()

        val response = client.get(
            "/worlds/$worldId/projects/$projectId/detail-content?view=plan"
        ) {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "plan-resource-table")
    }

    @Test
    fun `GET detail-content with old view=execute param maps to list lens`() = testApplication {
        setupRoutes()

        val response = client.get(
            "/worlds/$worldId/projects/$projectId/detail-content?view=execute"
        ) {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "plan-resource-table")
    }

    // -------------------------------------------------------------------------
    // No-plan fallback: ValidationError (all collected / no resources)
    // -------------------------------------------------------------------------

    @Test
    fun `GET detail-content renders empty state when no resources are defined`() = testApplication {
        val emptyProjectId = createProject(worldId)
        setupRoutes()

        val response = client.get(
            "/worlds/$worldId/projects/$emptyProjectId/detail-content?lens=list"
        ) {
            addAuthCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        // Page renders OK — definition controls + empty plan state
        assertContains(response.bodyAsText(), "plan-resource-table")
    }

    // -------------------------------------------------------------------------
    // Plan progress endpoint (PATCH /plan/progress)
    // -------------------------------------------------------------------------

    @Test
    fun `PATCH plan progress increments collected and returns updated row`() = testApplication {
        setupRoutesWithProgress()

        val itemId = "minecraft:iron_ingot"
        val required = 64L

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=$itemId&amount=1&required=$required")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // Updated row is returned
        assertContains(body, "plan-activity-minecraft-iron_ingot")
        // The row shows what is left, which is the number it leads with: 64 needed, 1 logged.
        assertContains(body, "work-row__left\"><span class=\"quantity__n\">63<")
        assertContains(body, "left of <span class=\"quantity\"><span class=\"quantity__n\">$required<")
        // Persisted to DB
        assertEquals(1, getProgressCollected(projectId, itemId))
        // Note: OOB overall-progress is only emitted when plan derivation succeeds.
        // In the Testcontainers environment there is no Minecraft graph, so it is omitted — no assertion here.
    }

    @Test
    fun `PATCH plan progress decrement is clamped to 0`() = testApplication {
        setupRoutesWithProgress()

        val itemId = "minecraft:gold_ingot"
        val required = 10L

        // First set some progress
        seedItemProgress(projectId, itemId, 3)

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=$itemId&amount=-100&required=$required")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(0, getProgressCollected(projectId, itemId))
    }

    @Test
    fun `PATCH plan progress clamped at required ceiling`() = testApplication {
        setupRoutesWithProgress()

        val itemId = "minecraft:diamond"
        val required = 5L

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=$itemId&amount=9999&required=$required")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(5, getProgressCollected(projectId, itemId))
    }

    @Test
    fun `PATCH plan progress with amount=0 returns 422`() = testApplication {
        setupRoutesWithProgress()

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&amount=0&required=64")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    }

    @Test
    fun `PATCH plan progress with required=0 returns 422`() = testApplication {
        setupRoutesWithProgress()

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&amount=1&required=0")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    }

    @Test
    fun `PATCH plan progress with missing itemId returns 400`() = testApplication {
        setupRoutesWithProgress()

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("amount=1&required=64")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `PATCH plan progress without auth returns redirect`() = testApplication {
        setupRoutesWithProgress()

        val unauthClient = createClient { followRedirects = false }
        val response = unauthClient.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&amount=1&required=64")
        }

        assertEquals(HttpStatusCode.Found, response.status)
    }

    @Test
    fun `PATCH plan progress by a non-member of the world returns 403`() = testApplication {
        setupRoutesWithProgress()
        val nonMember = createExtraUser()

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this, nonMember)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:iron_ingot&amount=1&required=64")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    // -------------------------------------------------------------------------
    // Fix 1 — derived activity progress persists and row reflects it
    // -------------------------------------------------------------------------

    @Test
    fun `PATCH plan progress for a derived item (no resource_gathering row) persists and row shows current`() = testApplication {
        // A derived item is an engine-intermediate that has NO resource_gathering row.
        // Progress must still persist and be returned in the updated row.
        setupRoutesWithProgress()

        val derivedItemId = "minecraft:oak_planks"
        val required = 100L

        val response = client.patch(
            "/worlds/$worldId/projects/$projectId/plan/progress"
        ) {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=$derivedItemId&amount=7&required=$required")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // Row for derived item is returned
        assertContains(body, "plan-activity-minecraft-oak_planks")
        // Row shows persisted value (7), not 0 (count markup is split)
        assertContains(body, "work-row__left\"><span class=\"quantity__n\">${required - 7}<")
        assertContains(body, "left of <span class=\"quantity\"><span class=\"quantity__n\">$required<")
        // Persisted in DB (no resource_gathering row needed)
        assertEquals(7, getProgressCollected(projectId, derivedItemId))
    }

    @Test
    fun `PATCH plan progress row current is cumulative across multiple increments for derived item`() = testApplication {
        setupRoutesWithProgress()

        val derivedItemId = "minecraft:oak_log"
        val required = 50L

        // First increment
        client.patch("/worlds/$worldId/projects/$projectId/plan/progress") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=$derivedItemId&amount=10&required=$required")
        }

        // Second increment
        val response = client.patch("/worlds/$worldId/projects/$projectId/plan/progress") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=$derivedItemId&amount=15&required=$required")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // Row shows accumulated total (25), not just the last delta (15) (count markup is split)
        assertContains(body, "work-row__left\"><span class=\"quantity__n\">${required - 25}<")
        assertContains(body, "left of <span class=\"quantity\"><span class=\"quantity__n\">$required<")
        assertEquals(25, getProgressCollected(projectId, derivedItemId))
    }

    // MCO-707: the swapped row is drawn by the same code as the page, so it has to be given the
    // item's stack size too, or a counter press turns "21 st" back into "1,281".
    @Test
    fun `PATCH plan progress keeps the row in boxes and stacks when the stack size is known`() = testApplication {
        setupRoutesWithProgress()
        seedStackSize("1.21.4", "minecraft:packed_ice", "Packed Ice (Block)", 64)

        val response = client.patch("/worlds/$worldId/projects/$projectId/plan/progress") {
            addAuthCookie(this)
            contentType(ContentType.Application.FormUrlEncoded)
            setBody("itemId=minecraft:packed_ice&amount=1000&required=2281")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        // 1,281 left rounds up to 21 stacks; the need, 2,281, to 2 boxes (the canvas's own numbers).
        assertContains(body, "work-row__left\"><span class=\"quantity__n\">21</span><span class=\"quantity__unit\">st</span>")
        assertContains(body, "left of <span class=\"quantity\"><span class=\"quantity__n\">2</span><span class=\"quantity__unit\">sb<")
    }

    // -------------------------------------------------------------------------
    // Routing helpers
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
                    get { call.handleGetProject() }
                    get("/detail-content") { call.handleGetDetailContent() }
                }
            }
        }
    }

    private fun ApplicationTestBuilder.setupRoutesWithProgress() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                route("/projects/{projectId}") {
                    install(ProjectParamPlugin)
                    patch("/plan/progress") { call.handleUpdatePlanProgress() }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // DB fixture helpers
    // -------------------------------------------------------------------------

    private fun createWorld(): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(
                name = "GatheringPlanner IT World",
                description = "test",
                version = MinecraftVersion.fromString("1.21.4")
            )
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, location_x, location_y, location_z, location_dimension) " +
                        "VALUES ('GP IT Project', ?, '', 'PLANNING', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, worldId) }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createResourceGathering(projectId: Int, required: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering (project_id, item_id, name, required) " +
                        "VALUES (?, 'minecraft:iron_ingot', 'Iron Ingot', ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setInt(2, required)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun seedItemProgress(projectId: Int, itemId: String, collected: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO resource_gathering_progress (project_id, item_id, collected, updated_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (project_id, item_id) DO UPDATE
                    SET collected = ?, updated_at = CURRENT_TIMESTAMP
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, itemId)
                stmt.setInt(3, collected)
                stmt.setInt(4, collected)
            }
        ).process(Unit)
    }

    /** Checked: a swallowed seed failure would read as an unknown stack size, which draws a plain count. */
    private fun seedStackSize(version: String, itemId: String, name: String, stackSize: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING"),
            parameterSetter = { stmt, _ -> stmt.setString(1, version) }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed version $version: ${it.error}") }
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO minecraft_items (version, item_id, item_name, max_stack_size, is_item) VALUES (?, ?, ?, ?, true) " +
                    "ON CONFLICT (version, item_id) DO UPDATE SET max_stack_size = EXCLUDED.max_stack_size"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, version)
                stmt.setString(2, itemId)
                stmt.setString(3, name)
                stmt.setInt(4, stackSize)
            }
        ).process(Unit).also { if (it is Result.Failure) fail("could not seed $itemId: ${it.error}") }
    }

    private fun getProgressCollected(projectId: Int, itemId: String): Int = runBlocking {
        DatabaseSteps.query<Pair<Int, String>, Int>(
            sql = SafeSQL.select(
                "SELECT COALESCE(collected, 0) FROM resource_gathering_progress WHERE project_id = ? AND item_id = ?"
            ),
            parameterSetter = { stmt, inp ->
                stmt.setInt(1, inp.first)
                stmt.setString(2, inp.second)
            },
            resultMapper = { rs -> if (rs.next()) rs.getInt(1) else 0 }
        ).process(Pair(projectId, itemId)).getOrNull() ?: 0
    }
}
