package app.mcorg.presentation.handler.project

import io.ktor.client.request.header
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.ServerData
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.minecraft.StoreMinecraftDataStep
import app.mcorg.pipeline.project.handleGetProject
import app.mcorg.pipeline.world.roadmap.handleGetWorldRoadmap
import app.mcorg.pipeline.resources.handleClearResourceSource
import app.mcorg.pipeline.resources.handleDeleteResourceGatheringItem
import app.mcorg.pipeline.resources.handleSetResourceSource
import app.mcorg.pipeline.resources.handleToggleResourceGatheringIgnored
import app.mcorg.pipeline.resources.handleUpdateResourceRequiredAmount
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.handler.WorldHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.ResourceGatheringIdParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.delete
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
import kotlin.test.assertTrue
import kotlin.test.assertIs

/**
 * How farm supply reads in the planner and the Field Log (MCO-299):
 * - an operational farm's items sit in "Collect" badged as a Farm
 * - a farm that is not running yet produces the partial-dependency notice instead
 * - a producing farm is not shelved with finished builds in the Field Log
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class FarmSupplySurfacingIT : WithUser() {

    private companion object {
        /**
         * The breakdown's heading for supplied items. Matched as markup: "Collect" alone is a
         * substring of too much else on the page to prove the group is there.
         */
        const val COLLECT_HEADING = """<span class="section-heading" role="heading" aria-level="3">Collect</span>"""

        /**
         * The same section once a running farm supplies a line: grouped by farm and ordered by how
         * long each runs (MCO-604). A linked project's lines still come under [COLLECT_HEADING].
         */
        const val FARM_COLLECT_HEADING = """<span class="section-heading" role="heading" aria-level="3">Collect · longest run first</span>"""

        /** The farm named on its block's heading, which is where Collect names the source now. */
        const val IRON_FARM_BLOCK = """<span class="collect-block__name">Iron Farm</span>"""
    }

    /** Whether the page collects anything from a farm, in either of the section's forms. */
    private fun collectsFromFarm(body: String) =
        body.contains(COLLECT_HEADING) || body.contains(FARM_COLLECT_HEADING) ||
            body.contains("Farm · Iron Farm") || body.contains(IRON_FARM_BLOCK)

    private val version = MinecraftVersion.Release(1, 97, 0)
    private val ironIngot = Item("minecraft:iron_ingot", "Iron Ingot")

    private var worldId: Int = 0
    private var consumerId: Int = 0
    private var farmId: Int = 0
    private var ingotsId: Int = 0

    @BeforeAll
    fun setup() {
        val stored = runBlocking {
            StoreMinecraftDataStep.process(
                ServerData(
                    version = version,
                    items = listOf(ironIngot),
                    sources = listOf(
                        // An iron golem, as an iron farm makes ingots. Ingots off an ore block
                        // would be unfarmable, and Worth a farm leaves those out (MCO-565).
                        ResourceSource(
                            type = ResourceSource.SourceType.LootTypes.ENTITY,
                            filename = "entities/iron_golem.json",
                            producedItems = listOf(ironIngot to ResourceQuantity.ItemQuantity(1))
                        )
                    )
                )
            )
        }
        assertIs<Result.Success<*>>(stored)

        worldId = createWorld("FarmSupplySurfacing IT World")
        consumerId = createProject(worldId, "Beacon Build", ProjectState.OPEN)
        farmId = createProject(worldId, "Iron Farm", ProjectState.OPEN)
        ingotsId = createResourceGathering(consumerId, ironIngot, required = 32)
        insertProduction(farmId, ironIngot, rate = 400)
    }

    @Test
    fun `a farm that is not running yet reads as a prerequisite, not a supplied row`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.OPEN)

        val body = client.get("/worlds/$worldId/projects/$consumerId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, "plan-pending-farms")
        assertContains(body, "Iron Farm")
        // MCO-461 turned MCO-299's promise into an ordering fact. The promise is still here as
        // the explanation, but the relationship leads — a *notice* is what let MCO-294 offer to
        // import this same farm again right beside it.
        assertContains(body, "Prerequisites")
        assertContains(body, "comes first")
        assertContains(body, "32 Iron Ingot")
        assertContains(body, "by hand until it is running")
        assertFalse(collectsFromFarm(body), "the item is still manual work")
    }

    /**
     * MCO-542. The roll-up is keyed by item id and the prerequisite edges carried only a name,
     * so before the edge grew an id this line sat under "No design yet" with the Prerequisites
     * section naming the farm for it at the bottom of the same page.
     */
    @Test
    fun `a farm-scale line a planned farm makes is named in Worth a farm`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.OPEN)
        val hall = createProject(worldId, "Storage Hall", ProjectState.OPEN)
        createResourceGathering(hall, ironIngot, required = 2_000)

        try {
            val body = client.get("/worlds/$worldId/projects/$hall") { addAuthCookie(this) }.bodyAsText()

            assertContains(body, "Worth a farm")
            assertContains(body, "Farm projects in this world cover 1 of them.")
            assertContains(body, "plan-farm-scale__planned")
            assertContains(body, """href="/worlds/$worldId/projects/$farmId"""")
            assertFalse(body.contains("No design yet"), "the only farm-scale line is answered")
            // Same farm, same item, in the section this one now agrees with.
            assertContains(body, "2,000 Iron Ingot")
        } finally {
            deleteProject(hall)
        }
    }

    @Test
    fun `once the farm is done the item moves to collect and the notice disappears`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DONE)

        val body = client.get("/worlds/$worldId/projects/$consumerId") { addAuthCookie(this) }.bodyAsText()

        assertContains(body, FARM_COLLECT_HEADING)
        // The farm is named once, on its block's heading, rather than on every line it supplies
        // (MCO-604): the per-line chip is hidden on a phone, the heading is not.
        assertContains(body, IRON_FARM_BLOCK)
        assertFalse(body.contains("plan-pending-farms"), "nothing is pending once the farm runs")

        setProjectState(farmId, ProjectState.OPEN)
    }

    /**
     * A farm line is an ordinary line: it prints what is left, and it can be logged against.
     *
     * MCO-403 gave supplied rows the quantity but no counter, reasoning that a supplied item
     * terminates its chain so a collected number "would never mark the row complete". The first
     * half is true; the second does not follow. The row prints a demand — 32 here, 50,000
     * gunpowder in a real world — and that is the finish line. Hauling it out of the farm is the
     * work, and it is what the counter is for.
     */
    @Test
    fun `a supplied row prints the demand and can be logged against`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DONE)

        val body = client.get("/worlds/$worldId/projects/$consumerId") { addAuthCookie(this) }.bodyAsText()

        // The quantity says whether the farm is anywhere near adequate, and it is the same number
        // the roadmap prints on that farm's edge.
        assertContains(body, """<span class="quantity work-row__left"><span class="quantity__n">32</span>""")
        // Where it comes from is named on its farm's block, above the line.
        assertContains(body, IRON_FARM_BLOCK)

        // Log asks for this line's work strip, so the affordance is the row endpoint carrying
        // this item id — a precise fact, rather than a class name found somewhere in the page.
        assertContains(body, "plan/row/minecraft%3Airon_ingot?working=true")
        // And the tick posts against the same progress endpoint every line uses. hx-vals is a
        // JSON attribute, so its quotes arrive escaped.
        assertContains(body, "&quot;itemId&quot;: &quot;minecraft:iron_ingot&quot;")

        setProjectState(farmId, ProjectState.OPEN)
    }

    @Test
    fun `a producing farm is listed as producing, not shelved`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DONE)

        val response = client.get("/worlds/$worldId/roadmap") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()

        assertContains(body.substringAfter("PRODUCING 1").substringBefore("rmg-section rmg-"), "Iron Farm")
        assertFalse(body.contains("SHELVED"), "a running farm is not shelf material")

        setProjectState(farmId, ProjectState.OPEN)
    }

    /** The Projects tab was the only way back to these until MCO-692. */
    @Test
    fun `a shelved project goes to the shelf, folded shut`() = testApplication {
        setupRoutes()
        val cancelled = createProject(worldId, "Abandoned Statue", ProjectState.SHELVED)
        val archived = createProject(worldId, "Old Base", ProjectState.SHELVED)

        val body = client.get("/worlds/$worldId/roadmap") { addAuthCookie(this) }.bodyAsText()

        val shelf = body.substringAfter("id=\"roadmap-shelved\"").substringBefore("</details>")
        assertContains(body, "<details class=\"rmg-section rmg-shelved\" id=\"roadmap-shelved\">", message = "not open")
        assertContains(shelf, "SHELVED 2")
        assertContains(shelf, "/worlds/$worldId/projects/$cancelled")
        assertContains(shelf, "/worlds/$worldId/projects/$archived")
        assertContains(shelf, "shelved")

        deleteProject(cancelled)
        deleteProject(archived)
    }

    /**
     * A farm that stopped keeps its record but supplies nothing (MCO-541). The item goes back to
     * manual work, nothing reads the farm as a prerequisite either — nobody is waiting on a farm
     * that will not be restarted — and it is shelved under its own name, not as producing.
     */
    @Test
    fun `a decommissioned farm stops supplying and is shelved as decommissioned`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DECOMMISSIONED)

        val plan = client.get("/worlds/$worldId/projects/$consumerId") { addAuthCookie(this) }.bodyAsText()
        assertFalse(collectsFromFarm(plan), "a stopped farm supplies nothing, and no line names it as the source")
        assertFalse(plan.contains("plan-pending-farms"), "and it is not a farm anyone is waiting on")
        assertFalse(plan.contains("comes first"), "so it is not a prerequisite")

        val roadmap = client.get("/worlds/$worldId/roadmap") { addAuthCookie(this) }.bodyAsText()
        assertContains(roadmap.substringAfter("STOPPED 1").substringBefore("rmg-section rmg-"), "Iron Farm")
        assertFalse(roadmap.contains("PRODUCING "), "it is not producing")
        assertFalse(roadmap.contains("SHELVED"), "and it is listed once, under STOPPED")

        setProjectState(farmId, ProjectState.OPEN)
    }

    /**
     * MCO-585. The source is an input to the plan — Manual opts the item out of farm supply — so
     * the panel's answer to setting it has to carry the plan too, or the row stays under "Collect"
     * until a reload. The panel section is still the main swap; the plan rides along
     * out of band, which keeps the panel open on the new state.
     */
    @Test
    fun `setting and clearing a source re-renders the plan with it`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DONE)
        val sourceUrl = "/worlds/$worldId/projects/$consumerId/resources/gathering/$ingotsId/source"

        try {
            val manual = client.patch(sourceUrl) {
                addAuthCookie(this)
                contentType(ContentType.Application.FormUrlEncoded)
                setBody("type=manual")
            }
            assertEquals(HttpStatusCode.OK, manual.status)
            val manualBody = manual.bodyAsText()
            assertContains(manualBody, "resource-panel__source-set", message = "the panel shows the new source")
            // The marker resource-panel.js reads to keep the panel open across this swap.
            assertContains(manualBody, """id="project-content" hx-swap-oob="true" data-out-of-band="true"""")
            assertContains(manualBody, """id="list-breakdown-view"""")
            assertFalse(collectsFromFarm(manualBody), "a manual item is not collected from the farm")

            val cleared = client.delete(sourceUrl) { addAuthCookie(this) }
            assertEquals(HttpStatusCode.OK, cleared.status)
            val clearedBody = cleared.bodyAsText()
            assertContains(clearedBody, "No source selected")
            assertContains(clearedBody, """id="project-content" hx-swap-oob="true"""")
            assertContains(clearedBody, FARM_COLLECT_HEADING)
            assertContains(clearedBody, IRON_FARM_BLOCK)
        } finally {
            setProjectState(farmId, ProjectState.OPEN)
            clearSource(ingotsId)
        }
    }

    /**
     * A project linked as an item's source supplies it just as a running farm does, so it files
     * under the same heading — "Collect", not "Collect from farms" — and the line names the project.
     */
    @Test
    fun `an item linked to a project is collected from it`() = testApplication {
        setupRoutes()
        val sourceUrl = "/worlds/$worldId/projects/$consumerId/resources/gathering/$ingotsId/source"

        try {
            val linked = client.patch(sourceUrl) {
                addAuthCookie(this)
                contentType(ContentType.Application.FormUrlEncoded)
                setBody("type=project&projectId=$farmId")
            }
            assertEquals(HttpStatusCode.OK, linked.status)
            val body = linked.bodyAsText()
            assertContains(body, COLLECT_HEADING)
            assertContains(body, "Project · Iron Farm")
        } finally {
            clearSource(ingotsId)
        }
    }

    /**
     * Ignoring changes the plan the same way a source does, so its response is the re-derived plan:
     * a table rendered without one has no group headings, and the breakdown would keep the ignored
     * item. Un-ignoring is where that shows here — the row comes back to its group.
     */
    @Test
    fun `un-ignoring a supplied item puts it back under collect without a reload`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DONE)
        val ignoreUrl = "/worlds/$worldId/projects/$consumerId/resources/gathering/$ingotsId/ignore"

        try {
            val ignored = client.patch(ignoreUrl) {
                addAuthCookie(this)
                header("HX-Current-URL", "http://localhost/worlds/$worldId/projects/$consumerId/checklist?edit=1")
            }
            assertEquals(HttpStatusCode.OK, ignored.status)
            assertContains(ignored.bodyAsText(), "plan-ignored-row-$ingotsId")

            val restored = client.patch(ignoreUrl) { addAuthCookie(this) }
            assertEquals(HttpStatusCode.OK, restored.status)
            val body = restored.bodyAsText()
            assertContains(body, """id="project-content"""")
            assertContains(body, FARM_COLLECT_HEADING)
            assertContains(body, """id="list-breakdown-view"""")
            assertFalse(body.contains("plan-ignored-row-$ingotsId"))
        } finally {
            setProjectState(farmId, ProjectState.OPEN)
            setIgnored(ingotsId, false)
        }
    }

    /**
     * A quantity is demand, so its edit answers with the re-derived plan — breakdown and header
     * included, not just its table row. It is edited from the table and from the open panel, so
     * the plan comes back out of band and the caller swaps nothing itself, which leaves the panel
     * open when it asked.
     */
    @Test
    fun `editing a quantity re-renders the plan with it`() = testApplication {
        setupRoutes()
        setProjectState(farmId, ProjectState.DONE)

        try {
            val response = client.patch("/worlds/$worldId/projects/$consumerId/resources/gathering/$ingotsId/required") {
                addAuthCookie(this)
                contentType(ContentType.Application.FormUrlEncoded)
                setBody("required=48")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertContains(body, """id="project-content" hx-swap-oob="true"""")
            // The breakdown's supplied line prints the new demand.
            assertContains(body, """<span class="quantity work-row__left"><span class="quantity__n">48</span>""")
            // And the header, which sits outside #project-content, totals it.
            assertContains(body, """hx-swap-oob="outerHTML:#overall-progress"""")
            assertContains(body, "Gathered ")
        } finally {
            setProjectState(farmId, ProjectState.OPEN)
            setRequired(ingotsId, 32)
        }
    }

    /** Deleting the last target answers with the plan's empty state, not an empty string. */
    @Test
    fun `deleting a resource re-renders the plan without it`() = testApplication {
        setupRoutes()
        val project = createProject(worldId, "Short-lived", ProjectState.OPEN)
        val rgId = createResourceGathering(project, ironIngot, required = 5)

        try {
            val response = client.delete("/worlds/$worldId/projects/$project/resources/gathering/$rgId?context=plan") {
                addAuthCookie(this)
            }
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertContains(body, """id="project-content"""")
            assertFalse(body.contains("plan-row-$rgId"))
            assertContains(body, "No gathering plan yet")
        } finally {
            deleteProject(project)
        }
    }

    // ---- routing ----------------------------------------------------------------

    /**
     * A storage-tracked line has no work strip (MCO-540): the strip is counters. A page opened
     * before the switch can still press Log, and must get the read-only line back rather than
     * steppers that every press then refuses.
     */
    @Test
    fun `a storage-tracked line asked for its work strip comes back read-only`() = testApplication {
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
        setProjectState(farmId, ProjectState.DONE)
        try {
            val tracked = createProject(worldId, "Tracked Build", ProjectState.OPEN)
            createResourceGathering(tracked, ironIngot, required = 32)
            tagReadableChestAndTrack(tracked)

            val body = client.get("/worlds/$worldId/projects/$tracked/plan/row/minecraft%3Airon_ingot?working=true") {
                addAuthCookie(this)
            }.bodyAsText()

            assertFalse(body.contains("work-strip"), "a tracked line came back as a strip of counters")
            assertFalse(body.contains("plan/progress"), "a tracked line came back with a control that writes")
            assertContains(body, "in none of 1 chest")
        } finally {
            setProjectState(farmId, ProjectState.OPEN)
        }
    }

    private fun tagReadableChestAndTrack(projectId: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO container_tags
                    (world_id, project_id, dimension, x, y, z, group_key, kind, tagged_by, state)
                VALUES (?, ?, 'minecraft:overworld', 0, 64, 0, '0,64,0', 'chest', ?, 'ok')
                """.trimIndent()
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, worldId); st.setInt(2, projectId); st.setInt(3, user.id)
            }
        ).process(Unit)
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE projects SET storage_tracked = true WHERE id = ?"),
            parameterSetter = { st, _ -> st.setInt(1, projectId) }
        ).process(Unit)
    }

    private fun ApplicationTestBuilder.setupRoutes() {
        routing {
            install(AuthPlugin)
            route("/worlds/{worldId}") {
                install(WorldParamPlugin)
                install(WorldParticipantPlugin)
                install(UpdateActiveWorldPlugin)
                get("/roadmap") { call.handleGetWorldRoadmap() }
                route("/projects") {
                    route("/{projectId}") {
                        install(ProjectParamPlugin)
                        get { call.handleGetProject() }
                        route("/resources/gathering/{resourceGatheringId}") {
                            install(ResourceGatheringIdParamPlugin)
                            patch("/source") { call.handleSetResourceSource() }
                            delete("/source") { call.handleClearResourceSource() }
                            patch("/ignore") { call.handleToggleResourceGatheringIgnored() }
                            patch("/required") { call.handleUpdateResourceRequiredAmount() }
                            delete { call.handleDeleteResourceGatheringItem() }
                        }
                    }
                }
            }
        }
    }

    // ---- fixtures ----------------------------------------------------------------

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name = name, description = "test", version = version)
        )
        (result as Result.Success).value
    }

    private fun createProject(worldId: Int, name: String, state: ProjectState): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', 'PLANNING', ?, 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
                stmt.setString(3, state.name)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createResourceGathering(projectId: Int, item: Item, required: Int): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering (project_id, item_id, name, required) VALUES (?, ?, ?, ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
                stmt.setString(3, item.name)
                stmt.setInt(4, required)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun setRequired(rgId: Int, required: Int) = runBlocking {
        DatabaseSteps.update<Int>(
            sql = SafeSQL.update("UPDATE resource_gathering SET required = ? WHERE id = ?"),
            parameterSetter = { stmt, id ->
                stmt.setInt(1, required)
                stmt.setInt(2, id)
            }
        ).process(rgId)
    }

    private fun setIgnored(rgId: Int, ignored: Boolean) = runBlocking {
        DatabaseSteps.update<Int>(
            sql = SafeSQL.update("UPDATE resource_gathering SET ignored = ? WHERE id = ?"),
            parameterSetter = { stmt, id ->
                stmt.setBoolean(1, ignored)
                stmt.setInt(2, id)
            }
        ).process(rgId)
    }

    private fun clearSource(rgId: Int) = runBlocking {
        DatabaseSteps.update<Int>(
            sql = SafeSQL.update("UPDATE resource_gathering SET source_type = NULL, solved_by_project_id = NULL WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) }
        ).process(rgId)
    }

    private fun insertProduction(projectId: Int, item: Item, rate: Int) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO project_productions (project_id, item_id, name, rate_per_hour) VALUES (?, ?, ?, ?)"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, item.id)
                stmt.setString(3, item.name)
                stmt.setInt(4, rate)
            }
        ).process(Unit)
    }

    private fun setProjectState(projectId: Int, state: ProjectState) = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE projects SET state = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, state.name)
                stmt.setInt(2, projectId)
            }
        ).process(Unit)
    }

    private fun deleteProject(projectId: Int) = runBlocking {
        DatabaseSteps.update<Int>(
            sql = SafeSQL.delete("DELETE FROM projects WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) }
        ).process(projectId)
    }
}
