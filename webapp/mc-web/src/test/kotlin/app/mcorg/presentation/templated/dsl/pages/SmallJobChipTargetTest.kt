package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.test.fixtures.TestDataFactory
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A small-job chip replaces itself, and says so without naming itself (MCO-655).
 *
 * A chip carries neither `hx-target` nor `hx-swap`: the target is htmx's default, the element that
 * sent the request, and `hx-swap="outerHTML"` sits once on the chip group. Measured in htmx 4 with
 * `implicitInheritance`: an `hx-target` on any ancestor is inherited by every chip below it, and an
 * inherited `hx-target="this"` names the ancestor, not the chip. Either would make one tick replace
 * the whole group. So the walk below checks every ancestor of every chip on a whole project page,
 * which is where such an attribute would arrive from.
 *
 * The page has no farm runs, so it walks the work section's chips, not a Collect block's. Those go
 * through the same `smallJobChips` box.
 *
 * The folded chips arrive when their fold first opens (MCO-819), so the walk runs on the page with
 * every fold opened ([openFolds]): a chip fetched into a fold has the same ancestors to inherit from.
 */
class SmallJobChipTargetTest {

    @Test
    fun `no chip on the page carries or inherits an hx-target, and each swaps itself outerHTML`() {
        val chips = chipsWithAncestors(openFolds(renderPage(), 1, 2, plan))

        assertTrue(chips.size > STRIP_SHOWS, "the walk reaches the chips folded under \"N more\": ${chips.size}")
        chips.forEach { (chip, ancestors) ->
            assertTrue("hx-target" !in chip.attributes, "a chip names its own target: ${chip.raw}")
            val inheritedTarget = ancestors.firstOrNull { "hx-target" in it.attributes }
            assertTrue(inheritedTarget == null, "a chip inherits a target from ${inheritedTarget?.raw}")
            val swap = (listOf(chip) + ancestors.asReversed()).firstNotNullOfOrNull { it.attributes["hx-swap"] }
            assertEquals("outerHTML", swap, "a chip that does not swap outerHTML nests the new chip inside itself: ${chip.raw}")
        }
    }

    @Test
    fun `the chip a tick answers with lands in a group that still swaps it outerHTML`() {
        val chip = chipsWithAncestors(openFolds(renderPage(), 1, 2, plan)).first().first
        assertTrue("hx-patch" in chip.attributes, "an open chip ticks: ${chip.raw}")
        assertTrue("hx-swap" !in chip.attributes, "the swap belongs to the group: ${chip.raw}")
    }

    private data class Tag(val name: String, val attributes: Map<String, String>, val raw: String)

    /** Each `button.small-job` with its open ancestors, outermost first. kotlinx.html closes every tag. */
    private fun chipsWithAncestors(html: String): List<Pair<Tag, List<Tag>>> {
        val void = setOf("input", "br", "img", "meta", "link", "hr", "source", "col", "wbr", "path", "circle", "rect", "use")
        val stack = ArrayDeque<Tag>()
        val chips = mutableListOf<Pair<Tag, List<Tag>>>()
        Regex("""<(/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*)>""").findAll(html).forEach { m ->
            val (closing, name, rest) = m.destructured
            if (closing == "/") {
                if (stack.lastOrNull()?.name == name) stack.removeLast()
                return@forEach
            }
            if (name in void || rest.endsWith("/")) return@forEach
            val attributes = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)="([^"]*)"""").findAll(rest)
                .associate { it.groupValues[1] to it.groupValues[2] }
            val tag = Tag(name, attributes, m.value)
            if (name == "button" && attributes["class"]?.split(" ")?.contains("small-job") == true) {
                chips += tag to stack.toList()
            }
            stack.addLast(tag)
        }
        return chips
    }

    private val plan: GatheringPlan = run {
        val big = node("minecraft:stone", 20_000L)
        val tail = (1..TAIL).map { node("minecraft:${TAIL_ITEMS[it % TAIL_ITEMS.size]}_$it", 1L) }
        val nodes = (listOf(big) + tail).associateBy { it.item.id }
        GatheringPlan(nodes = nodes, targets = nodes.values.map { PlanTarget(it.item, it.quantity) })
    }

    private fun renderPage(): String {
        return projectDetailPage(
            user = TestDataFactory.createTestTokenProfile(id = 1),
            project = Project(
                id = 2, worldId = 1, name = "Wall", description = "", state = ProjectState.OPEN, location = null,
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
    }

    private fun node(id: String, quantity: Long) = PlanNode(
        item = Item(id, id.removePrefix("minecraft:")), quantity = quantity, crafts = quantity, leftover = 0,
        status = PlanNodeStatus.RAW_GATHER,
        source = SourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/${id.removePrefix("minecraft:")}.json"),
    )

    private companion object {
        /** More than the strip shows before "N more", so the folded chips are walked too. */
        const val TAIL = 40

        /** `SMALL_JOB_CHIPS` in ProjectDetailPage.kt. */
        const val STRIP_SHOWS = 24
        val TAIL_ITEMS = listOf("cyan_wool", "oak_planks", "glass", "dirt")
    }
}
