package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleDismissReadyOffer
import app.mcorg.pipeline.project.handleGetDetailContent
import app.mcorg.pipeline.project.handleGetProject
import app.mcorg.pipeline.project.handleUpdateProjectStateInline
import app.mcorg.pipeline.resources.commonsteps.UpsertProgressByRgIdInput
import app.mcorg.pipeline.resources.commonsteps.UpsertProgressStep
import app.mcorg.pipeline.task.handleCompleteActionTask
import app.mcorg.pipeline.task.handleCreateActionTask
import app.mcorg.pipeline.task.handleDeleteActionTask
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.plugins.ActionTaskParamPlugin
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.ProjectParamPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.plugins.WorldParamPlugin
import app.mcorg.presentation.plugins.WorldParticipantPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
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

/** MCO-737: Next up names a task, and offers Mark done when everything is gathered and ticked. */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class ReadyToMarkDoneIT : WithUser() {

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = runBlocking {
            (CreateWorldStep(user).process(
                CreateWorldInput(name = "Ready IT", description = "test", version = MinecraftVersion.fromString("1.21.4"))
            ) as Result.Success).value
        }
    }

    @Test
    fun `everything gathered and every task ticked offers Mark done, and Seam does not set it`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 10, collected = 10)
        createTask(project, "Clear the site", completed = true)
        createTask(project, "Spawn-proof", completed = true)

        val body = page(project)

        assertContains(body, "Ready to mark done.")
        assertContains(body, "Everything is gathered and all 2 tasks are ticked. Seam can&#39;t see the build, so it stays Building until you say it stands.".replace("&#39;", "'"), message = body)
        assertContains(body, "id=\"ready-mark-done\"")
        assertContains(body, "id=\"ready-not-yet\"")
        assertEquals("OPEN", stateOf(project), "the offer never changes the state")
    }

    @Test
    fun `gathered but a task open is not ready, and Next up names the task`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 10, collected = 10)
        createTask(project, "Clear the site", completed = true)
        createTask(project, "Remove final remnants of stone", completed = false)

        val body = page(project)

        assertFalse(body.contains("Ready to mark done."), "tasks alone left open must not read as ready")
        assertFalse(body.contains("ready-mark-done"))
        assertContains(body, "next-up__task\">Remove final remnants of stone<")
        assertContains(body, "The first open task.")
    }

    @Test
    fun `every task ticked but gathering left is not ready`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 10, collected = 4)
        createTask(project, "Clear the site", completed = true)

        assertFalse(page(project).contains("Ready to mark done."))
    }

    @Test
    fun `Not yet survives a reload, and a new task or a changed quantity brings the offer back`() = testApplication {
        setupRoutes()
        val project = createProject()
        val rg = gather(project, required = 10, collected = 10)
        createTask(project, "Clear the site", completed = true)
        assertContains(page(project), "ready-not-yet")

        val dismissed = client.post("/worlds/$worldId/projects/$project/plan/ready/dismiss") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, dismissed.status)
        assertFalse(dismissed.bodyAsText().contains("ready-mark-done"), "the answer is the plan without the offer")
        assertFalse(page(project).contains("ready-mark-done"), "still gone after a reload")

        // A new task is a change; once it is ticked the project is ready again, on new facts.
        val extra = createTask(project, "One more thing", completed = false)
        client.patch("/worlds/$worldId/projects/$project/tasks/$extra/complete") { addAuthCookie(this) }
        assertContains(page(project), "ready-mark-done")

        client.post("/worlds/$worldId/projects/$project/plan/ready/dismiss") { addAuthCookie(this) }
        assertFalse(page(project).contains("ready-mark-done"))

        // So is a changed quantity.
        runBlocking {
            DatabaseSteps.update<Int>(
                sql = SafeSQL.update("UPDATE resource_gathering SET required = 12 WHERE id = ?"),
                parameterSetter = { stmt, id -> stmt.setInt(1, id) }
            ).process(rg)
            UpsertProgressStep.process(UpsertProgressByRgIdInput(rg, 12))
        }
        assertContains(page(project), "ready-mark-done")
    }

    @Test
    fun `Mark done goes through the state route and asks the page to refresh`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 5, collected = 5)

        val response = client.patch("/worlds/$worldId/projects/$project/meta/state") {
            addAuthCookie(this)
            setBody(FormDataContent(parameters { append("state", "DONE"); append("refresh", "true") }))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("true", response.headers["HX-Refresh"])
        assertEquals("DONE", stateOf(project))
    }

    @Test
    fun `ticking the last task asks for a redraw, and the offer and header Mark done are there`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 5, collected = 5)
        val task = createTask(project, "Last thing", completed = false)
        assertFalse(page(project).contains("ready-mark-done"))

        val ticked = client.patch("/worlds/$worldId/projects/$project/tasks/$task/complete") { addAuthCookie(this) }
        assertEquals("true", ticked.headers["HX-Refresh"], "Next up, the offer and the header read the tasks")
        val after = page(project)
        assertContains(after, "ready-mark-done")
        assertContains(after, "Mark done")

        val unticked = client.patch("/worlds/$worldId/projects/$project/tasks/$task/complete") { addAuthCookie(this) }
        assertEquals("true", unticked.headers["HX-Refresh"])
        assertFalse(page(project).contains("ready-mark-done"))

        val deleted = client.delete("/worlds/$worldId/projects/$project/tasks/$task") { addAuthCookie(this) }
        assertEquals("true", deleted.headers["HX-Refresh"])
        assertContains(page(project), "ready-mark-done", message = "deleting the only open task leaves nothing outstanding")
    }

    @Test
    fun `creating a task on a ready project asks for a redraw, and the offer and header Mark done go`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 5, collected = 5)
        createTask(project, "Done already", completed = true)
        val before = page(project)
        assertContains(before, "ready-mark-done")
        assertContains(before, "Mark done")

        val created = client.post("/worlds/$worldId/projects/$project/tasks") {
            addAuthCookie(this)
            setBody(FormDataContent(parameters { append("name", "A brand new task") }))
        }

        assertEquals(HttpStatusCode.OK, created.status)
        assertEquals("true", created.headers["HX-Refresh"], "the header's Mark done sits outside the planner swap")
        // htmx reloads on HX-Refresh without swapping, so nothing is rendered for it (MCO-817).
        assertEquals("", created.bodyAsText(), "a body would be thrown away")
        val after = page(project)
        assertFalse(after.contains("ready-mark-done"), "an open task withdraws the offer")
        assertFalse(after.contains("Mark done"), "and the header's Mark done")
    }

    @Test
    fun `a non-member cannot dismiss the offer`() = testApplication {
        setupRoutes()
        val project = createProject()
        gather(project, required = 5, collected = 5)
        val outsider = createExtraUser()

        val response = client.post("/worlds/$worldId/projects/$project/plan/ready/dismiss") { addAuthCookie(this, outsider) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertContains(page(project), "ready-mark-done")
    }

    // -------------------------------------------------------------------------

    private suspend fun ApplicationTestBuilder.page(project: Int): String =
        client.get("/worlds/$worldId/projects/$project") { addAuthCookie(this) }.bodyAsText()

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
                    patch("/meta/state") { call.handleUpdateProjectStateInline() }
                    post("/plan/ready/dismiss") { call.handleDismissReadyOffer() }
                    post("/tasks") { call.handleCreateActionTask() }
                    route("/tasks/{taskId}") {
                        install(ActionTaskParamPlugin)
                        patch("/complete") { call.handleCompleteActionTask() }
                        delete { call.handleDeleteActionTask() }
                    }
                }
            }
        }
    }

    private fun createProject(): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                        "VALUES ('Ready project', ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, worldId) }
        ).process(Unit) as Result.Success).value
    }

    private fun gather(projectId: Int, required: Int, collected: Int): Int = runBlocking {
        val id = (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering (project_id, item_id, name, required) " +
                        "VALUES (?, 'minecraft:iron_ingot', 'Iron Ingot', ?) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setInt(2, required)
            }
        ).process(Unit) as Result.Success).value
        UpsertProgressStep.process(UpsertProgressByRgIdInput(id, collected))
        id
    }

    private fun createTask(projectId: Int, name: String, completed: Boolean): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO action_task (project_id, name, completed, position) " +
                        "VALUES (?, ?, ?, (SELECT COALESCE(MAX(position) + 1, 0) FROM action_task WHERE project_id = ?)) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, name)
                stmt.setBoolean(3, completed)
                stmt.setInt(4, projectId)
            }
        ).process(Unit) as Result.Success).value
    }

    private fun stateOf(projectId: Int): String = runBlocking {
        DatabaseSteps.query<Int, String>(
            sql = SafeSQL.select("SELECT state FROM projects WHERE id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> if (rs.next()) rs.getString(1) else "" }
        ).process(projectId).getOrNull() ?: ""
    }
}
