package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

class TaskListTest {

    /**
     * The task list loads oldest first (`GetActionTasksForProjectStep`: `ORDER BY t.id`), so a
     * task just added belongs at the bottom. Swapping it in at the top showed it there until the
     * next reload moved it (MCO-610).
     */
    @Test
    fun `a new task is appended where the reload puts it`() {
        val html = createHTML().div { addTaskInline(worldId = 1, projectId = 2) }
        assertTrue(html.contains("hx-target=\"#task-list\""), html)
        assertTrue(html.contains("hx-swap=\"beforeend\""), html)
    }
}
