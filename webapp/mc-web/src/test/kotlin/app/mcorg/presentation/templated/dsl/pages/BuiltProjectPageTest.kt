package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectProduction
import app.mcorg.domain.model.project.ProjectProductionMode
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.pipeline.resources.FarmModeRate
import app.mcorg.pipeline.resources.ItemAsk
import app.mcorg.pipeline.resources.ModeAsk
import app.mcorg.pipeline.resources.PlanAsk
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class BuiltProjectPageTest {

    private fun project(state: ProjectState) = Project(
        id = 5, worldId = 3, name = "Witch hut farm", description = "",
        state = state, location = null, tasksTotal = 0, tasksCompleted = 0, importedFromIdea = null,
        createdAt = ZonedDateTime.now(), updatedAt = ZonedDateTime.now(),
    )

    private fun prod(id: Int, itemId: String, name: String, rate: Int, modeId: Int? = null) =
        ProjectProduction(id, 5, itemId, name, rate, modeId)

    private fun render(
        state: ProjectState,
        productions: ProductionsView = ProductionsView(emptyList()),
        asks: FarmAsks? = null,
        tasks: List<ActionTask> = emptyList(),
    ) = gatheringPlannerFragment(
        project(state), emptyList(), tasks, null, isRenewable = { true }, stackSizes = StackSizes.UNKNOWN,
        productions = productions, farmAsks = asks,
    )

    private val witch = ProductionsView(listOf(
        prod(1, "minecraft:glass_bottle", "Glass Bottle (Item)", 785),
        prod(2, "minecraft:stick", "Stick (Item)", 1580),
        prod(3, "minecraft:spider_eye", "Spider Eye (Item)", 100),
        prod(4, "minecraft:potion", "Potion (Item)", 50),
    ))

    private fun asked(vararg items: ItemAsk) = FarmAsks(
        farmId = 5,
        asked = listOf(ModeAsk(null, null, 0, items.toList())),
        rates = listOf(FarmModeRate(5, null, null, 0, "minecraft:stick", 1580)),
    )

    private fun ask(itemId: String, name: String, rate: Int, vararg plans: PlanAsk) = ItemAsk(itemId, name, rate, plans.toList())

    /**
     * Mobile round: "+ Add what it makes" on a built project updated the panel and the header chip,
     * and left MAKES, FEEDS and "nothing made" as they were until a reload. The listener lived in
     * Collect, which a built project does not draw.
     */
    @Test
    fun `a built project fetches itself again when a production changes`() {
        val html = render(ProjectState.DONE)

        assertContains(html, """hx-trigger="productionsChanged from:body"""")
        assertContains(html, """hx-get="/worlds/3/projects/5/detail-content?oob=true"""")
    }

    @Test
    fun `a done farm shows MAKES with a row per production and rates as N per hour`() {
        val html = render(ProjectState.DONE, witch)

        assertContains(html, "Makes")
        assertContains(html, "Edit what it makes")
        assertContains(html, "785 / hour")
        assertContains(html, "1,580 / hour")
        assertEquals(4, Regex("""makes-table__item""").findAll(html).count())
        assertFalse(html.contains("(Item)"), "the item component drops the kind suffix")
    }

    @Test
    fun `a farm with modes gets a mode column`() {
        val modes = listOf(ProjectProductionMode(9, 5, "Oak Mode", 0))
        val html = render(ProjectState.DONE, ProductionsView(listOf(prod(1, "minecraft:oak_log", "Oak Log", 4000, modeId = 9)), modes))

        assertContains(html, "<th>Mode</th>")
        assertContains(html, "Oak Mode")
    }

    @Test
    fun `FEEDS names how long to run, one row per item, and what nothing asks for`() {
        val asks = asked(
            ask("minecraft:stick", "Stick (Item)", 1580, PlanAsk(8, "Storage System", 21_573)),
            ask("minecraft:glass_bottle", "Glass Bottle (Item)", 785, PlanAsk(8, "Storage System", 100)),
        )
        val html = render(ProjectState.DONE, witch, asks)

        assertContains(html, "Run it about 13.7 h.")
        assertContains(html, "Stick sets the time: 21,573 at 1,580 / hour.")
        assertContains(html, "/worlds/3/projects/8")
        assertContains(html, "Nothing asks for Spider Eye and Potion.")
        assertFalse(html.contains("Set it to"))
    }

    @Test
    fun `FEEDS shows three rows on a phone and counts the rest`() {
        val items = (1..6).map { ask("minecraft:item_$it", "Item $it", 6000, PlanAsk(8, "Plan", 100L * it)) }
        val html = render(ProjectState.DONE, witch, asked(*items.toTypedArray()))

        assertContains(html, "3 more items, under 10 min each")
    }

    @Test
    fun `done with nothing listed says so and offers to add, without a plan or Tasks section`() {
        val html = render(ProjectState.DONE)

        assertContains(html, "Nothing is listed as made here. If it is a farm, add what it makes and how much an hour, and the other plans collect from it.")
        assertContains(html, "+ Add what it makes")
        assertContains(html, "+ Add a task")
        assertFalse(html.contains("No gathering plan yet"))
        assertFalse(html.contains("Tasks ·"))
        assertFalse(html.contains("checklist-door"))
        assertFalse(html.contains("What I need"))
    }

    @Test
    fun `decommissioned shows MADE as a record and what the state means`() {
        val html = render(ProjectState.DECOMMISSIONED, witch)

        assertContains(html, "Made")
        assertContains(html, "made-record")
        assertContains(html, "None of this supplies other plans now. Back in use makes it Done again, and they collect from it.")
        assertFalse(html.contains("Feeds"))
        assertFalse(html.contains("No gathering plan yet"))
    }

    @Test
    fun `a project that is not built keeps its plan`() {
        val html = render(ProjectState.OPEN)

        assertContains(html, "Nothing planned yet.")
        assertFalse(html.contains("farm-makes"))
    }
}
