package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.ActivityGroup
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.test.fixtures.TestDataFactory
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A fold of small-job chips is drawn shut and empty, and its chips are fetched when it opens
 * (MCO-819). What the page leaves out and what the fold answers with must add up to the chips the
 * page used to draw, each once.
 */
class PlanFoldTest {

    private val tailIds = (1..TAIL).map { "minecraft:cobweb_$it" }

    private val plan: GatheringPlan = run {
        val nodes = (listOf(node("minecraft:stone", 20_000L)) + tailIds.map { node(it, 1L) }).associateBy { it.item.id }
        GatheringPlan(nodes = nodes, targets = nodes.values.map { PlanTarget(it.item, it.quantity) })
    }

    /** The chips the page drew before MCO-819: every line the section folds out of its rows. */
    private val chipLines = ActivitySectionLayout.of(
        sectionOrder(ActivityGroup.GATHER, plan.activityList),
        plan.activityList.sumOf { it.quantity },
    ).folded.map { "plan-activity-${it.item.id.replace(':', '-')}" }

    @Test
    fun `the page draws the strip's first chips and none of the folded ones`() {
        val page = renderPage()

        assertTrue(chipLines.size > SMALL_JOB_CHIPS, "the fixture folds chips: ${chipLines.size}")
        assertEquals(chipLines.take(SMALL_JOB_CHIPS), chipIds(page), "in the order the section draws them")
        assertTrue(page.contains("${chipLines.size - SMALL_JOB_CHIPS} more"), "the fold still says how many it holds")
    }

    @Test
    fun `opening every fold brings back each chip the page used to draw, once`() {
        val opened = chipIds(openFolds(renderPage(), WORLD, PROJECT, plan))

        assertEquals(opened.distinct(), opened, "no chip arrives twice")
        assertEquals(chipLines, opened, "the fold's chips follow the strip's, in the section's order")
    }

    @Test
    fun `the placeholder listens to the fold it sits in, and the fold carries no request`() {
        val page = renderPage()
        val fold = PlanFold.Strip(ActivityGroup.GATHER)

        val details = Regex("""<details[^>]*id="${fold.detailsId}"[^>]*>""").find(page)?.value
        assertTrue(details != null, "the fold has the id its placeholder listens to")
        assertTrue("hx-" !in details, "a request on the details is inherited by every chip inside: $details")
        assertTrue(
            page.contains("""hx-get="${fold.url(WORLD, PROJECT)}" hx-trigger="toggle once from:#${fold.detailsId}""""),
            "the placeholder fetches its own fold on the first toggle",
        )
    }

    @Test
    fun `a fold's key names it again`() {
        listOf(
            PlanFold.Strip(ActivityGroup.CRAFT),
            PlanFold.Strip(ActivityGroup.COLLECT_SUPPLIED),
            PlanFold.Collect(farmId = 12, mode = null),
            PlanFold.Collect(farmId = 12, mode = 3),
        ).forEach { assertEquals(it, PlanFold.parse(it.key)) }
        listOf("", "strip-", "strip-nope", "farm-x-all", "farm-1-", "farm-1-two", "../row").forEach {
            assertNull(PlanFold.parse(it), it)
        }
    }

    @Test
    fun `a group with no strip has no fold`() {
        assertNull(foldedChipStates(PlanFold.Strip(ActivityGroup.NEEDS_ATTENTION), plan, emptyList()) { error("no state") })
        assertNull(foldedChipStates(PlanFold.Collect(1, null), plan, emptyList()) { error("no state") })
    }

    private fun chipIds(html: String): List<String> =
        Regex("""<button class="small-job[^"]*"[^>]*\bid="([^"]+)"""").findAll(html).map { it.groupValues[1] }.toList()

    private fun renderPage(): String = projectDetailPage(
        user = TestDataFactory.createTestTokenProfile(id = 1),
        project = Project(
            id = PROJECT, worldId = WORLD, name = "Wall", description = "", state = ProjectState.OPEN, location = null,
            tasksTotal = 0, tasksCompleted = 0, createdAt = ZonedDateTime.now(), updatedAt = ZonedDateTime.now(),
        ),
        worldName = "Survival",
        resources = emptyList(),
        tasks = emptyList(),
        isWorldAdmin = true,
        plan = plan,
        isRenewable = { true },
        stackSizes = StackSizes.UNKNOWN,
    )

    private fun node(id: String, quantity: Long) = PlanNode(
        item = Item(id, id.removePrefix("minecraft:")), quantity = quantity, crafts = quantity, leftover = 0,
        status = PlanNodeStatus.RAW_GATHER,
        source = SourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/${id.removePrefix("minecraft:")}.json"),
    )

    private companion object {
        const val WORLD = 1
        const val PROJECT = 2
        const val TAIL = 40
    }
}
