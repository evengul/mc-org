package app.mcorg.presentation.templated.dsl.pages

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The rows of a Uses table (MCO-452, board U4). */
class FarmUsesTest {

    private val bone = "minecraft:bone_meal"
    private val sevenModes = listOf("Oak", "Spruce", "Birch", "Jungle", "Acacia", "Dark Oak", "Cherry")

    @Test
    fun `without modes there is no mode label`() {
        val rows = useRows(listOf(ModeUse(bone, null, null)), allModes = emptyList())

        assertEquals(listOf(UseRow(bone, null, null)), rows)
    }

    @Test
    fun `a use every mode shares at one rate is one row, All 7 modes`() {
        val rows = useRows(sevenModes.map { ModeUse(bone, it, null) }, sevenModes)

        assertEquals(listOf(UseRow(bone, "All 7 modes", null)), rows)
    }

    @Test
    fun `the one mode that differs is named, and the rest are the other modes after it`() {
        val uses = sevenModes.map { ModeUse(bone, it, if (it == "Cherry") 2400 else 1800) }

        assertEquals(
            listOf(UseRow(bone, "Cherry", 2400), UseRow(bone, "6 other modes", 1800)),
            useRows(uses, sevenModes),
        )
    }

    @Test
    fun `modes sharing a rate on an item not every mode uses are named, in the farm's order`() {
        val uses = listOf(ModeUse(bone, "Cherry", 100), ModeUse(bone, "Oak", 100))

        assertEquals(listOf(UseRow(bone, "Oak, Cherry", 100)), useRows(uses, sevenModes))
    }

    @Test
    fun `a blank rate is not measured, never zero`() {
        assertNull(useRateText(null))
        assertEquals("0 / hour", useRateText(0))
        assertEquals("2,400 / hour", useRateText(2400))
    }
}
