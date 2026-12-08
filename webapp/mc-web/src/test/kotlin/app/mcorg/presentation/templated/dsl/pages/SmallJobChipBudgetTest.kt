package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNode
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanTarget
import app.mcorg.pipeline.minecraft.StackSizes
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A small-job chip stays within 900 bytes (MCO-655).
 *
 * The chip is the unit a long plan is made of: a 554-material build drew 579 of them, 433 KB of a
 * 562 KB page, and `listRerenderFragment` sends them all again after a single-row change. The
 * budget was chosen from the real page after the glyph moved to a sprite and the swap to the chip
 * box: the median chip on that page was 747 bytes and the largest 830, and this worst case, the
 * longest id in the game (`minecraft/item-ids.txt`) with a seven-digit count, is 871. So a name
 * alone cannot push a chip over.
 *
 * Going over is not wrong in itself. It means the page grows by the excess times every material,
 * so decide it on purpose and move the number here.
 */
class SmallJobChipBudgetTest {

    @Test
    fun `a chip for a long-named item stays within the budget`() {
        val id = "minecraft:wayfinder_armor_trim_smithing_template"
        val activity = GatheringPlan(
            nodes = mapOf(
                id to PlanNode(
                    item = Item(id, "Wayfinder Armor Trim Smithing Template (Item)"), quantity = 1_234_567,
                    crafts = 1_234_567, leftover = 0, status = PlanNodeStatus.RAW_GATHER,
                    source = SourceNode(ResourceSource.SourceType.LootTypes.BLOCK, "blocks/stone.json"),
                )
            ),
            targets = listOf(PlanTarget(Item(id, "Wayfinder Armor Trim Smithing Template (Item)"), 1_234_567)),
        ).activityList.single()
        val state = workRowStateOf(activity, mapOf(id to 12), stackSizes = StackSizes.UNKNOWN)

        val html = createHTML().div { smallJobChips { smallJobChip(9999, 99999, state) } }
        val chip = Regex("""<button class="small-job.*?</button>""", RegexOption.DOT_MATCHES_ALL).find(html)!!.value

        val bytes = chip.toByteArray().size
        assertTrue(bytes <= BUDGET, "a chip is $bytes bytes, over the $BUDGET-byte budget:\n$chip")
    }

    private companion object {
        const val BUDGET = 900
    }
}
