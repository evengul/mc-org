package app.mcorg.presentation.templated.dsl.pages

import kotlin.test.Test
import kotlin.test.assertEquals

/** MCO-741: the open row's steppers follow how far the item stacks. */
class WorkStepsTest {

    private fun amounts(stackSize: Int?) = workSteps(stackSize).map { it.amount }

    @Test
    fun `a stack of 64 steps by item, stack and shulker box`() {
        assertEquals(listOf(-1728, -64, -1, 1, 64, 1728), amounts(64))
        assertEquals(listOf("−1 sb", "−1 st", "−1", "+1", "+1 st", "+1 sb"), workSteps(64).map { it.label })
    }

    @Test
    fun `a banner stacks to 16 so its box is 432`() {
        assertEquals(listOf(-432, -16, -1, 1, 16, 432), amounts(16))
    }

    @Test
    fun `an item that does not stack steps by one`() {
        assertEquals(listOf(-1, 1), amounts(1))
        assertEquals(listOf("−1", "+1"), workSteps(1).map { it.label })
    }

    @Test
    fun `an unknown stack size gets plain item steps, never a guessed 64`() {
        assertEquals(listOf(-1, 1), amounts(null))
    }
}
