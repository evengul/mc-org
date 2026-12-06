package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectProduction
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.minecraft.StackSizes
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** MCO-739: a new project has one empty state, and it goes as soon as anything exists. */
class NothingPlannedTest {

    private val project = Project(
        id = 5, worldId = 3, name = "Redstone Crafting Area", description = "", state = ProjectState.OPEN,
        location = null, tasksTotal = 0, tasksCompleted = 0, importedFromIdea = null,
        createdAt = ZonedDateTime.now(), updatedAt = ZonedDateTime.now(),
    )

    private fun render(productions: ProductionsView = ProductionsView(emptyList())) = gatheringPlannerFragment(
        project, emptyList(), emptyList(), null, isRenewable = { true }, stackSizes = StackSizes.UNKNOWN,
        productions = productions,
    )

    @Test
    fun `an empty project shows the one panel with every way in`() {
        val html = render()

        assertContains(html, "Nothing planned yet.")
        assertContains(html, "Seam works out how to get each item")
        assertContains(html, "empty-state")
        assertContains(html, """href="/worlds/3/projects/5/checklist?edit=1"""")
        assertContains(html, ">Add resources<")
        assertContains(html, ">Upload schematic<")
        assertContains(html, "+ Add a task")
        assertContains(html, "A farm? Say what it makes")
        assertContains(html, """data-production-panel-url="/worlds/3/projects/5/productions/panel"""")
        assertContains(html, ">Add what it makes<")
    }

    @Test
    fun `it is the only thing under the header`() {
        val html = render()

        assertFalse(html.contains("No gathering plan yet"))
        assertFalse(html.contains("plan-empty-state"))
        assertFalse(html.contains("plan-panel"))
    }

    @Test
    fun `a project that says what it makes is not empty`() {
        val html = render(ProductionsView(listOf(ProjectProduction(1, 5, "minecraft:stick", "Stick (Item)", 100, null))))

        assertFalse(html.contains("Nothing planned yet."))
        assertTrue(html.contains("plan-panel"))
    }

    /** Mobile round: adding what it makes from this panel left the page as it was until a reload. */
    @Test
    fun `the empty state fetches itself again when a production changes`() {
        val html = render()

        assertContains(html, """hx-trigger="productionsChanged from:body"""")
        assertContains(html, """hx-get="/worlds/3/projects/5/detail-content?oob=true"""")
    }

    @Test
    fun `nothing planned needs no plan, no resources, no tasks and no productions`() {
        assertTrue(isNothingPlanned(null, emptyList(), emptyList(), ProductionsView(emptyList())))
    }
}
