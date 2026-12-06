package app.mcorg.presentation.handler.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.handleGetDetailContent
import app.mcorg.pipeline.project.handleGetProject
import app.mcorg.pipeline.task.commonsteps.GetActionTasksForProjectStep
import app.mcorg.pipeline.task.handleCompleteActionTask
import app.mcorg.pipeline.task.handleCreateActionTask
import app.mcorg.pipeline.task.handleDeleteActionTask
import app.mcorg.pipeline.task.handleMoveGathering
import app.mcorg.pipeline.task.handleMoveTask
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
import io.ktor.client.request.delete
import io.ktor.client.request.forms.FormDataContent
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
import kotlin.test.assertTrue

/** MCO-736: tasks and the Gathering block are one ordered plan, and the player moves them with buttons. */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class PlanOrderIT : WithUser() {

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = runBlocking {
            (CreateWorldStep(user).process(
                CreateWorldInput(name = "Plan order IT", description = "test", version = MinecraftVersion.fromString("1.21.4"))
            ) as Result.Success).value
        }
    }

    // -------------------------------------------------------------------------
    // Rendering
    // -------------------------------------------------------------------------

    @Test
    fun `an unarranged project reads gathering first and the tasks in written order`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        createTask(project, "alpha"); createTask(project, "beta")

        assertEquals(listOf("G", "alpha", "beta"), planOrder(page(project)))
    }

    @Test
    fun `a project with only tasks shows the panel with no Gathering block`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = false)
        createTask(project, "alpha")

        val body = page(project)
        assertContains(body, "id=\"plan-panel\"")
        assertEquals(listOf("alpha"), planOrder(body))
        assertFalse(body.contains("plan-panel__item--gathering"))
    }

    @Test
    fun `done tasks fold into one line and ticking does not move a task`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        val a = createTask(project, "alpha"); createTask(project, "beta"); createTask(project, "gamma")

        val before = planOrder(page(project))
        client.patch("/worlds/$worldId/projects/$project/tasks/$a/complete") { addAuthCookie(this) }
        val body = page(project)

        assertContains(body, "1 done: alpha")
        // The ticked task leaves the open list for the fold; the rest keep their places.
        assertEquals(before - "alpha", planOrder(body).filter { it != "alpha" })
        val fragment = client.get("/worlds/$worldId/projects/$project/detail-content?arrange=true") { addAuthCookie(this) }.bodyAsText()
        assertEquals(before, planOrder(fragment), "arranging lists every task, done included, in place")
        assertFalse(fragment.contains("plan-done-fold"))
    }

    @Test
    fun `arrange mode gives every stop up and down buttons with the ends disabled`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        createTask(project, "alpha")

        assertFalse(page(project).contains("plan-panel__move"))
        val body = client.get("/worlds/$worldId/projects/$project/detail-content?arrange=true") { addAuthCookie(this) }.bodyAsText()
        assertEquals(4, Regex("plan-panel__move ").findAll(body).count())
        assertEquals(2, Regex("""plan-panel__move[^"]*"[^>]*disabled""").findAll(body).count())
        assertContains(body, "Done arranging")
    }

    /** Mobile round: the whole gathering block between the tasks made arranging them a long scroll. */
    @Test
    fun `arranging folds the gathering block to one line`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        createTask(project, "alpha")

        val page = page(project)
        assertFalse(page.contains("plan-panel__gathering-folded"))
        val body = client.get("/worlds/$worldId/projects/$project/detail-content?arrange=true") { addAuthCookie(this) }.bodyAsText()
        val gathering = body.substringAfter("plan-panel__item--gathering").substringBefore("</li>")
        assertContains(gathering, "plan-panel__gathering-folded")
        assertContains(gathering, "folded while arranging")
        assertEquals(listOf("G", "alpha"), planOrder(body), "still a stop with its buttons, in its place")
        // A production changed from the header while arranging refreshes into Arrange mode, not out of it.
        assertContains(body, "detail-content?oob=true&amp;arrange=true")
    }

    // -------------------------------------------------------------------------
    // Moving
    // -------------------------------------------------------------------------

    @Test
    fun `a task moves up and down and the order survives a reload`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = false)
        createTask(project, "alpha"); createTask(project, "beta"); val c = createTask(project, "gamma")

        val up = client.patch("/worlds/$worldId/projects/$project/tasks/$c/move?direction=up") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, up.status)
        assertContains(up.bodyAsText(), "Done arranging", message = "the answer stays in arrange mode")
        assertEquals(listOf("alpha", "gamma", "beta"), planOrder(page(project)))

        client.patch("/worlds/$worldId/projects/$project/tasks/$c/move?direction=down") { addAuthCookie(this) }
        assertEquals(listOf("alpha", "beta", "gamma"), planOrder(page(project)))
    }

    @Test
    fun `the Gathering block moves past tasks, and the mod sees the tasks in the same order`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        val a = createTask(project, "alpha"); createTask(project, "beta")

        client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this) }
        assertEquals(listOf("alpha", "G", "beta"), planOrder(page(project)))
        client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=down") { addAuthCookie(this) }
        assertEquals(listOf("G", "alpha", "beta"), planOrder(page(project)))

        client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this) }
        client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this) }
        assertEquals(listOf("alpha", "beta", "G"), planOrder(page(project)))
        val apiOrder = (runBlocking { GetActionTasksForProjectStep.process(project) } as Result.Success).value.map { it.name }
        assertEquals(listOf("alpha", "beta"), apiOrder, "/api/v1 reads the same step: tasks in plan order, gathering left out")
    }

    @Test
    fun `moving past either end is refused`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        val a = createTask(project, "alpha")

        // G alpha: the block is first and the task is last.
        val gatheringUp = client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=up") { addAuthCookie(this) }
        val taskDown = client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=down") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.Conflict, gatheringUp.status)
        assertEquals(HttpStatusCode.Conflict, taskDown.status)
        assertEquals(listOf("G", "alpha"), planOrder(page(project)))
    }

    @Test
    fun `a tasks-only project has no invisible Gathering block to swap with`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = false)
        val a = createTask(project, "alpha"); createTask(project, "beta")

        val response = client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=down") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf("beta", "alpha"), planOrder(page(project)), "alpha moved past beta, not past a block nobody sees")
    }

    @Test
    fun `moving a task another tab already deleted is a refusal, not a server error`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = false)
        val a = createTask(project, "alpha"); createTask(project, "beta")
        // Warms the route's existence cache, so the delete below reaches the handler as a race would.
        client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=down") { addAuthCookie(this) }
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM action_task WHERE id = ?"),
                parameterSetter = { stmt, _ -> stmt.setInt(1, a) }
            ).process(Unit)
        }

        val response = client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=down") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.Conflict, response.status)
    }

    @Test
    fun `a direction that is neither up nor down is a bad request`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = false)
        val a = createTask(project, "alpha")

        val response = client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=sideways") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `a non-member of the world cannot move anything`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        val a = createTask(project, "alpha"); createTask(project, "beta")
        val outsider = createExtraUser()

        val task = client.patch("/worlds/$worldId/projects/$project/tasks/$a/move?direction=down") { addAuthCookie(this, outsider) }
        val gathering = client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this, outsider) }
        assertEquals(HttpStatusCode.Forbidden, task.status)
        assertEquals(HttpStatusCode.Forbidden, gathering.status)
        assertEquals(listOf("G", "alpha", "beta"), planOrder(page(project)))
    }

    // -------------------------------------------------------------------------
    // Adding and deleting
    // -------------------------------------------------------------------------

    @Test
    fun `a new task goes to the bottom, below a block that was moved to the end`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        createTask(project, "alpha")
        client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this) }

        val created = client.post("/worlds/$worldId/projects/$project/tasks") {
            addAuthCookie(this)
            setBody(FormDataContent(parameters { append("name", "omega task") }))
        }
        assertEquals(HttpStatusCode.OK, created.status)
        assertEquals(listOf("alpha", "G", "omega task"), planOrder(page(project)))
    }

    @Test
    fun `deleting a task before the block keeps the block where it was among what is left`() = testApplication {
        setupRoutes()
        val project = createProject(withResource = true)
        val a = createTask(project, "alpha"); createTask(project, "beta")
        client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this) }
        client.patch("/worlds/$worldId/projects/$project/plan/order/gathering?direction=down") { addAuthCookie(this) }
        assertEquals(listOf("alpha", "beta", "G"), planOrder(page(project)))

        client.delete("/worlds/$worldId/projects/$project/tasks/$a") { addAuthCookie(this) }
        assertEquals(listOf("beta", "G"), planOrder(page(project)))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** The plan's stops in page order: task names, and `G` for the Gathering block. */
    private fun planOrder(html: String): List<String> {
        val start = html.indexOf("plan-panel__items")
        assertTrue(start >= 0, "no plan list in: $html")
        return Regex("""task-row__name[^"]*">([^<]+)<|plan-panel__item--gathering""").findAll(html.substring(start))
            .map { it.groupValues[1].ifEmpty { "G" } }.toList()
    }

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
                    route("/tasks") {
                        post { call.handleCreateActionTask() }
                        route("/{taskId}") {
                            install(ActionTaskParamPlugin)
                            patch("/complete") { call.handleCompleteActionTask() }
                            patch("/move") { call.handleMoveTask() }
                            delete { call.handleDeleteActionTask() }
                        }
                    }
                    route("/plan") {
                        patch("/order/gathering") { call.handleMoveGathering() }
                    }
                }
            }
        }
    }

    private fun createProject(withResource: Boolean): Int = runBlocking {
        val id = (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, state, location_x, location_y, location_z, location_dimension) " +
                        "VALUES ('Plan order project', ?, '', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, worldId) }
        ).process(Unit) as Result.Success).value
        if (withResource) {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert(
                    "INSERT INTO resource_gathering (project_id, item_id, name, required) " +
                            "VALUES (?, 'minecraft:iron_ingot', 'Iron Ingot', 10) RETURNING id"
                ),
                parameterSetter = { stmt, _ -> stmt.setInt(1, id) }
            ).process(Unit)
        }
        id
    }

    /** Written the way the app writes one: at the bottom of the project's tasks. */
    private fun createTask(projectId: Int, name: String): Int = runBlocking {
        (DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO action_task (project_id, name, completed, position) " +
                        "VALUES (?, ?, FALSE, (SELECT COALESCE(MAX(position) + 1, 0) FROM action_task WHERE project_id = ?)) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, name)
                stmt.setInt(3, projectId)
            }
        ).process(Unit) as Result.Success).value
    }
}
