package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.ProjectProduction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Rates in the production panel read "N / hour", as everywhere else (MCO-777). */
class ProductionPanelTest {

    @Test
    fun `the panel's rate inputs are labelled per hour, never per hr`() {
        val html = productionsPanelFragment(
            worldId = 1,
            projectId = 2,
            view = ProductionsView(listOf(ProjectProduction(id = 3, projectId = 2, itemId = "minecraft:bone", name = "Bone", ratePerHour = 700))),
        )
        assertFalse(html.contains("/hr"), "no rate in the panel is written /hr")
        // One beside the existing row's input, one beside the add form's.
        assertEquals(2, Regex("""production-row__unit">/ hour<""").findAll(html).count())
        assertTrue(html.contains("""placeholder="rate""""))
    }
}
