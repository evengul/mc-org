package app.mcorg.pipeline.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.project.ProjectPhase
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.project.commonsteps.GetProjectListStep
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class GetProjectListStepTest : WithUser() {

    private var worldId: Int = 0

    @BeforeAll
    fun setup() {
        worldId = createWorld("ProjectList StepTest World")
    }

    // Its own world: the class's shared one gains projects from the other tests, and method
    // order is not fixed — run after any of them, "no projects" was false (MCO-570).
    @Test
    fun `returns empty list when world has no projects`() {
        val emptyWorldId = createWorld("ProjectList StepTest Empty World")
        val result = runBlocking {
            GetProjectListStep(emptyWorldId).process(Unit)
        }
        assertIs<Result.Success<*>>(result)
        assertTrue((result as Result.Success).value.isEmpty())
    }

    @Test
    fun `returns project list items when projects exist`() {
        val projectId = createProject("List Item Test Project")

        val result = runBlocking {
            GetProjectListStep(worldId).process(Unit)
        }

        assertIs<Result.Success<*>>(result)
        val projects = (result as Result.Success).value
        val project = projects.find { it.id == projectId }
        assertTrue(project != null, "Created project should be in the list")
        assertEquals("List Item Test Project", project.name)
        assertEquals(ProjectState.OPEN, project.state)
        assertEquals(ProjectPhase.PLANNED, project.phase)
        assertEquals(0, project.tasksTotal)
        assertEquals(0, project.tasksDone)
        assertEquals(0, project.resourcesRequired)
        assertEquals(0, project.resourcesGathered)
        assertEquals(null, project.nextTaskName)
    }

    @Test
    fun `populates next task name from action_task`() {
        val projectId = createProject("NextTask Test Project")
        createActionTask(projectId, "My First Task")

        val result = runBlocking {
            GetProjectListStep(worldId).process(Unit)
        }

        assertIs<Result.Success<*>>(result)
        val projects = (result as Result.Success).value
        val project = projects.find { it.id == projectId }
        assertTrue(project != null)
        assertEquals("My First Task", project.nextTaskName)
        assertEquals(1, project.tasksTotal)
        assertEquals(0, project.tasksDone)
    }

    @Test
    fun `an open project reads as planned until a task is done, then as building`() {
        val projectId = createProject("Derived Phase Project")
        createActionTask(projectId, "Clear the site")

        assertEquals(ProjectPhase.PLANNED, listed(projectId).phase)

        completeTasks(projectId)
        assertEquals(ProjectPhase.BUILDING, listed(projectId).phase)
    }

    @Test
    fun `an open project reads as building once anything is collected`() {
        val projectId = createProject("Collected Phase Project")
        collectSomething(projectId)

        assertEquals(ProjectPhase.BUILDING, listed(projectId).phase)
    }

    @Test
    fun `a paused project reads as paused whatever its progress`() {
        val projectId = createProject("Paused Phase Project")
        collectSomething(projectId)
        setState(projectId, "PAUSED")

        assertEquals(ProjectPhase.PAUSED, listed(projectId).phase)
    }

    @Test
    fun `completed projects are sorted to bottom`() {
        val idleProjectId = createProject("Idle Project")
        val completedProjectId = createProject("Completed Project")
        markProjectCompleted(completedProjectId)

        val result = runBlocking {
            GetProjectListStep(worldId).process(Unit)
        }

        assertIs<Result.Success<*>>(result)
        val projects = (result as Result.Success).value
        val idleIndex = projects.indexOfFirst { it.id == idleProjectId }
        val completedIndex = projects.indexOfFirst { it.id == completedProjectId }
        assertTrue(idleIndex >= 0 && completedIndex >= 0)
        assertTrue(idleIndex < completedIndex, "Idle project should appear before completed project")
    }

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(
                name = name,
                description = "test",
                version = MinecraftVersion.fromString("1.21.4")
            )
        )
        (result as Result.Success).value
    }

    private fun createProject(name: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, location_x, location_y, location_z, location_dimension) " +
                        "VALUES (?, ?, '', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun createActionTask(projectId: Int, taskName: String): Unit = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO action_task (project_id, name, completed) VALUES (?, ?, false) RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, projectId)
                stmt.setString(2, taskName)
            }
        ).process(Unit)
    }

    private fun markProjectCompleted(projectId: Int): Unit = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE projects SET state = 'DONE' WHERE id = ?"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) }
        ).process(Unit)
    }

    private fun listed(projectId: Int) = runBlocking {
        val projects = (GetProjectListStep(worldId).process(Unit) as Result.Success).value
        projects.single { it.id == projectId }
    }

    private fun completeTasks(projectId: Int): Unit = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE action_task SET completed = true WHERE project_id = ?"),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) }
        ).process(Unit)
    }

    private fun setState(projectId: Int, state: String): Unit = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update("UPDATE projects SET state = ? WHERE id = ?"),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, state)
                stmt.setInt(2, projectId)
            }
        ).process(Unit)
    }

    private fun collectSomething(projectId: Int): Unit = runBlocking {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO resource_gathering_progress (project_id, item_id, collected) VALUES (?, 'minecraft:stone', 5) RETURNING project_id"
            ),
            parameterSetter = { stmt, _ -> stmt.setInt(1, projectId) }
        ).process(Unit)
    }
}
