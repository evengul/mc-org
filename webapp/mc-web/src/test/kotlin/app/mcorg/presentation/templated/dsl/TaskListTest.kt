package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

class TaskListTest {

    /**
     * A new task goes to the bottom of the plan, and where that is depends on where the Gathering
     * block sits, so the answer is the whole plan rather than a row appended to a list (MCO-736;
     * before it, MCO-610 pinned `beforeend` on the list).
     */
    @Test
    fun `a new task swaps in the whole plan`() {
        val html = createHTML().div { addTaskInline(worldId = 1, projectId = 2) }
        assertTrue(html.contains("hx-target=\"#project-content\""), html)
        assertTrue(html.contains("hx-swap=\"outerHTML\""), html)
    }
}
