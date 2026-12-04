package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.resources.ResourceGatheringItem
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

/**
 * The resource panel's Required count (MCO-707 rule 2): the plain count, and beside it the exact
 * boxes and stacks. The first cut set `data-stack-size` after the label was written, which
 * kotlinx.html refuses at render time — every panel with a known stack size answered 500.
 */
class ResourcePanelQuantityTest {

    private val hopper = ResourceGatheringItem(
        id = 7, projectId = 1, itemId = "minecraft:hopper", name = "Hopper (Block)",
        required = 5_635, collected = 0, ignored = false,
    )

    @Test
    fun `a known stack size draws the exact breakdown beside the plain count`() {
        val html = resourceDetailPanelFragment(1, 1, hopper, emptyList(), stackSize = 64)

        assertContains(html, """data-stack-size="64"""")
        assertContains(html, """<span class="resource-panel__qty-display">5,635</span>""")
        // 5,635 = 3 × 1,728 + 7 × 64 + 3, the Hopper node on the MCO-608 drill board.
        assertContains(
            html,
            """<span class="quantity__n">3</span><span class="quantity__unit">sb</span> """ +
                """<span class="quantity__n">7</span><span class="quantity__unit">st</span> <span class="quantity__n">3</span>""",
        )
    }

    @Test
    fun `an unknown stack size draws the plain count alone`() {
        val html = resourceDetailPanelFragment(1, 1, hopper, emptyList(), stackSize = null)

        assertContains(html, """<span class="resource-panel__qty-display">5,635</span>""")
        assertFalse(html.contains("data-stack-size"), html)
        assertFalse(html.contains("quantity__unit"), html)
    }
}
