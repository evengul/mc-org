package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.test.fixtures.TestDataFactory
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** MCO-735: each state draws its own badge and the buttons that state allows, and nothing else. */
class ProjectHeaderTest {

    private fun project(
        state: ProjectState,
        started: Boolean = false,
        reason: String? = null,
    ) = Project(
        id = 7, worldId = 3, name = "Copper Library", description = "", state = state, location = null,
        tasksTotal = 0, tasksCompleted = 0, started = started,
        decommissionReason = reason,
        decommissionedAt = if (state == ProjectState.DECOMMISSIONED) ZonedDateTime.parse("2026-09-14T10:00:00Z") else null,
        completedAt = if (state == ProjectState.DONE) ZonedDateTime.parse("2026-08-01T10:00:00Z") else null,
        createdAt = ZonedDateTime.now(), updatedAt = ZonedDateTime.now(),
    )

    private fun row(required: Int, collected: Int) = ResourceGatheringItem(
        id = 1, projectId = 7, itemId = "minecraft:sand", name = "Sand", required = required, collected = collected,
    )

    private fun task(id: Int, done: Boolean) = ActionTask(id = id, projectId = 7, name = "t$id", completed = done)

    private fun render(
        project: Project,
        resources: List<ResourceGatheringItem> = emptyList(),
        tasks: List<ActionTask> = emptyList(),
    ): String = createHTML().div {
        projectHeader(project, TestDataFactory.createTestTokenProfile(), resources, tasks, null, emptyMap(), ProductionsView(emptyList()))
    }

    private fun buttons(html: String): List<String> =
        Regex("""project-heading__state[^>]*>([^<]+)<""").findAll(html).map { it.groupValues[1] }.toList()

    // ---- one test per state: badge and buttons ----------------------------

    @Test
    fun `planned reads dashed and offers no state button, since Pause is in settings`() {
        val html = render(project(ProjectState.OPEN, started = false))
        assertContains(html, "badge badge--planned\">Planned<")
        assertEquals(emptyList(), buttons(html))
    }

    @Test
    fun `building reads lapis and offers no state button`() {
        val html = render(project(ProjectState.OPEN, started = true))
        assertContains(html, "badge badge--building\">Building<")
        assertEquals(emptyList(), buttons(html))
    }

    @Test
    fun `paused reads amber, offers Resume and says it is skipped`() {
        val html = render(project(ProjectState.PAUSED))
        assertContains(html, "badge badge--paused\">Paused<")
        assertEquals(listOf("Resume"), buttons(html))
        assertContains(html, "Next up and the roadmap skip it until you resume.")
    }

    @Test
    fun `ready to mark done offers Mark done as the primary button`() {
        val html = render(project(ProjectState.OPEN, started = true), listOf(row(10, 10)), listOf(task(1, true)))
        assertEquals(listOf("Mark done"), buttons(html))
        assertTrue(Regex("""btn--primary[^>]*>Mark done<""").containsMatchIn(html) || html.contains("btn--primary project-heading__state"), html)
    }

    @Test
    fun `gathered with a task open does not offer Mark done`() {
        val html = render(project(ProjectState.OPEN, started = true), listOf(row(10, 10)), listOf(task(1, true), task(2, false)))
        assertEquals(emptyList(), buttons(html))
    }

    @Test
    fun `done reads green, says since when, and offers Reopen`() {
        val html = render(project(ProjectState.DONE))
        assertContains(html, "badge badge--done\">Done<")
        assertEquals(listOf("Reopen"), buttons(html))
        assertContains(html, "Done since ")
    }

    @Test
    fun `decommissioned reads muted solid, says why it stopped and offers Back in use`() {
        val html = render(project(ProjectState.DECOMMISSIONED, reason = "moved base"))
        assertContains(html, "badge badge--decom\">Decommissioned<")
        assertEquals(listOf("Back in use"), buttons(html))
        assertContains(html, "Stopped 14 Sep 2026: moved base")
    }

    @Test
    fun `shelved reads dotted, says it is off the roadmap and offers Take off the shelf`() {
        val html = render(project(ProjectState.SHELVED))
        assertContains(html, "badge badge--shelved\">Shelved<")
        assertEquals(listOf("Take off the shelf"), buttons(html))
        assertContains(html, "Left off the roadmap.")
    }

    // ---- the line under the h1 -------------------------------------------

    @Test
    fun `gathered and tasks are two separate meters, never one number`() {
        val html = render(project(ProjectState.OPEN, started = true), listOf(row(46_553, 0)), (1..8).map { task(it, it <= 6) })
        assertContains(html, "Gathered 0 of 46,553")
        assertContains(html, "Tasks 6 of 8")
        assertContains(html, "id=\"overall-progress\"")
        assertContains(html, "id=\"header-tasks\"")
    }

    @Test
    fun `no tasks leaves the tasks element empty, there for a first task to swap into`() {
        val html = render(project(ProjectState.OPEN))
        assertContains(html, "id=\"header-tasks\"")
        assertFalse(html.contains("Tasks 0 of 0"))
    }

    // ---- one Edit for name and location ----------------------------------

    @Test
    fun `one Edit opens name and location as one form, and the per-field editors are gone`() {
        val html = render(project(ProjectState.OPEN))
        assertEquals(1, Regex("project-heading__edit").findAll(html).count())
        assertContains(html, "hx-patch=\"/worlds/3/projects/7/meta\"")
        assertContains(html, "name=\"name\"")
        assertContains(html, "name=\"x\"")
        assertContains(html, "name=\"z\"")
        assertFalse(html.contains("project-meta-field__edit"))
        assertFalse(html.contains("/meta/name"))
        assertFalse(html.contains("/meta/location"))
    }

    @Test
    fun `settings has no gear`() {
        val html = render(project(ProjectState.OPEN))
        assertContains(html, ">Settings<")
        assertFalse(html.contains("⚙"))
    }
}
