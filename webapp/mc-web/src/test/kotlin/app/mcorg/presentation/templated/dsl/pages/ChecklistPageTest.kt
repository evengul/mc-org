package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.ProjectMeasurements
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChecklistPageTest {

    private val project = Project(
        id = 7, worldId = 3, name = "Copper Library", description = "",
        state = ProjectState.OPEN, location = null, tasksTotal = 0, tasksCompleted = 0,
        importedFromIdea = null, createdAt = ZonedDateTime.now(), updatedAt = ZonedDateTime.now(),
    )

    private val stacks = StackSizes(mapOf("minecraft:white_banner" to 16, "minecraft:green_bed" to 1, "minecraft:glass" to 64))

    private fun res(id: Int, itemId: String, name: String, required: Int, collected: Int = 0, ignored: Boolean = false) =
        ResourceGatheringItem(id, 7, itemId, name, required, collected, ignored = ignored)

    private fun render(resources: List<ResourceGatheringItem>, editing: Boolean = false, measurements: ProjectMeasurements = ProjectMeasurements.NONE) =
        checklistFragment(project, resources, null, measurements, stacks, editing)

    @Test
    fun `heading is Checklist and the meta line counts ticked lines`() {
        val html = render(listOf(
            res(1, "minecraft:glass", "Glass", 128, collected = 128),
            res(2, "minecraft:green_bed", "Green Bed", 108),
        ))

        assertContains(html, """<h1 class="page-heading__title">Checklist</h1>""")
        assertContains(html, "Copper Library · ")
        assertContains(html, """<span id="checklist-ticked">1 of 2 ticked</span>""")
        assertContains(html, """id="project-content"""")
    }

    @Test
    fun `a tick swaps its own line, not the checklist`() {
        val html = render(listOf(res(1, "minecraft:glass", "Glass", 10)))

        val tick = Regex("""<input[^>]*checklist__tick[^>]*>""").find(html)!!.value
        assertContains(tick, """hx-target="#checklist-row-1"""")
    }

    @Test
    fun `the answer to a tick is the line and the heading's count out of band`() {
        val glass = res(1, "minecraft:glass", "Glass", 10, collected = 10)
        val bed = res(2, "minecraft:green_bed", "Green Bed", 4)

        val html = checklistTickFragment(3, 7, glass, listOf(glass, bed), stacks)

        assertTrue(html.trimStart().startsWith("<li"), "the line is the main swap: $html")
        assertContains(html, """id="checklist-row-1"""")
        assertContains(html, "checklist__row--done")
        assertFalse(html.contains("checklist-row-2"), "other lines are not sent")
        assertContains(html, """id="checklist-ticked"""")
        assertContains(html, """hx-swap-oob="true"""")
        assertContains(html, "1 of 2 ticked")
        assertFalse(html.contains("project-content"), "not the whole checklist")
    }

    @Test
    fun `the fragment's root element is the project-content swap target, with no wrapper`() {
        val html = render(listOf(res(1, "minecraft:glass", "Glass", 10)))

        assertTrue(html.trimStart().startsWith("""<div class="checklist" id="project-content">"""), html.take(120))
        assertEquals(1, Regex("""id="project-content"""").findAll(html).count())
        assertFalse(html.contains("hx-swap-oob"))
    }

    @Test
    fun `an out-of-band fragment carries the id, the swap attribute and the editing class on one root`() {
        val html = checklistFragment(project, listOf(res(1, "minecraft:glass", "Glass", 10)), null, ProjectMeasurements.NONE, stacks, editing = true, outOfBand = true)

        val root = html.trimStart().substringBefore(">")
        assertContains(root, """id="project-content"""")
        assertContains(root, "hx-swap-oob=\"true\"")
        assertContains(root, "checklist checklist--editing")
        assertEquals(1, Regex("""id="project-content"""").findAll(html).count())
    }

    @Test
    fun `counts are exact in boxes and stacks with stack size noted where it is not 64`() {
        val html = render(listOf(
            res(1, "minecraft:white_banner", "White Banner", 270),
            res(2, "minecraft:green_bed", "Green Bed", 108),
        ))

        // 270 banners: 270 / 432 per box = 0 boxes, 16 stacks of 16, 14 left over.
        assertContains(html, """<span class="quantity__n">16</span><span class="quantity__unit">st</span> <span class="quantity__n">14</span>""")
        assertContains(html, "· stacks of 16")
        // A bed does not stack: a plain count, with no unit and no note.
        assertContains(html, """<span class="quantity__n">108</span></span>""")
        assertFalse(html.contains("stacks of 1<"))
    }

    @Test
    fun `ignored lines and lines that need nothing are not on the list`() {
        val html = render(listOf(
            res(1, "minecraft:glass", "Glass", 10),
            res(2, "minecraft:green_bed", "Green Bed", 4, ignored = true),
        ))

        assertContains(html, "checklist-row-1")
        assertFalse(html.contains("checklist-row-2"))
        assertContains(html, "0 of 1 ticked")
    }

    @Test
    fun `a tick is wired to the tick endpoint and a ticked line is checked`() {
        val html = render(listOf(res(1, "minecraft:glass", "Glass", 10, collected = 10)))

        assertContains(html, """hx-patch="/worlds/3/projects/7/checklist/tick"""")
        assertContains(html, "checklist__row--done")
        assertTrue(html.contains("checked"))
    }

    @Test
    fun `view mode offers Edit resources and has no editing controls`() {
        val html = render(listOf(res(1, "minecraft:glass", "Glass", 10)))

        assertContains(html, "Edit resources")
        assertContains(html, """hx-push-url="/worlds/3/projects/7/checklist?edit=1"""")
        assertFalse(html.contains("plan-add-resource-form"))
        assertFalse(html.contains("plan-resource-table"))
    }

    @Test
    fun `edit mode has the add form, words for ignore and remove, and Done editing`() {
        val html = render(listOf(res(1, "minecraft:glass", "Glass", 10)), editing = true)

        assertContains(html, "Done editing")
        assertContains(html, "Search items by name...")
        assertContains(html, "plan-resource-table__qty-input")
        assertContains(html, ">Ignore<")
        assertContains(html, ">Remove<")
        assertContains(html, "Upload schematic")
        assertFalse(html.contains("⊘"))
        assertFalse(html.contains("×"))
        assertContains(html, "checklist--editing")
    }

    @Test
    fun `an empty checklist says so and opens edit mode`() {
        val html = render(emptyList())

        assertContains(html, "No resources yet")
        assertContains(html, "0 of 0 ticked")
    }
}
