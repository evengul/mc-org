package app.mcorg.pipeline.idea.commonsteps

import app.mcorg.domain.model.idea.IdeaModeKind
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MCO-805, board WR3: a design saved with one way that has a list is a design with one list. */
class DesignListsTest {

    private val stone = mapOf("minecraft:stone" to 256)
    private val oneModule = IdeaProductionModeInput("1 module", mapOf("minecraft:cobblestone" to 231_000), IdeaModeKind.BUILD_TIME, stone)
    private val fourModules = IdeaProductionModeInput("4 modules", mapOf("minecraft:cobblestone" to 924_000), IdeaModeKind.BUILD_TIME, mapOf("minecraft:stone" to 1024))

    @Test
    fun `one way to build it left becomes the base list and a way to run it with its name`() {
        val lists = listOf(oneModule).listsToSave(emptyMap())

        assertEquals(stone, lists.baseList)
        assertEquals(listOf(oneModule.copy(kind = IdeaModeKind.RUNTIME, requirements = emptyMap())), lists.modes)
        assertTrue(lists.oneList)
        assertNull(lists.baseListWay)
    }

    @Test
    fun `two ways with lists stay two ways, and no base list is stored`() {
        val lists = listOf(oneModule, fourModules).listsToSave(emptyMap())

        assertEquals(listOf(oneModule, fourModules), lists.modes)
        assertEquals(emptyMap(), lists.baseList)
        assertFalse(lists.oneList)
    }

    @Test
    fun `the MCO-802 handover runs first, and its two lists are not folded back`() {
        val running = IdeaProductionModeInput("Single", mapOf("minecraft:cobblestone" to 1200))
        val lists = listOf(running, fourModules).listsToSave(mapOf("minecraft:stone" to 64))

        assertEquals("Single", lists.baseListWay)
        assertFalse(lists.oneList)
        assertEquals(emptyMap(), lists.baseList)
        assertEquals(listOf(IdeaModeKind.BUILD_TIME, IdeaModeKind.BUILD_TIME), lists.modes.map { it.kind })
    }

    @Test
    fun `a way to build it beside ways to run it stays a way to build it`() {
        val slow = IdeaProductionModeInput("Slow", mapOf("minecraft:cobblestone" to 1200))
        val lists = listOf(slow, oneModule).listsToSave(emptyMap())

        assertEquals(emptyMap(), lists.baseList)
        assertEquals(listOf(slow, oneModule), lists.modes)
        assertFalse(lists.oneList)
    }

    @Test
    fun `an empty block beside the one way is not a way, since the save drops it`() {
        val nothingYet = IdeaProductionModeInput("8 modules", emptyMap(), IdeaModeKind.BUILD_TIME)
        val lists = listOf(oneModule, nothingYet).listsToSave(emptyMap())

        assertEquals(stone, lists.baseList)
        assertTrue(lists.oneList)
    }

    @Test
    fun `a design with no way lists keeps its base list`() {
        val base = mapOf("minecraft:stone" to 64)
        val running = IdeaProductionModeInput("", mapOf("minecraft:cobblestone" to 1200))
        val lists = listOf(running).listsToSave(base)

        assertEquals(base, lists.baseList)
        assertEquals(listOf(running), lists.modes)
        assertFalse(lists.oneList)
        assertNull(lists.baseListWay)
    }

    @Test
    fun `an unnamed lone way is folded back too`() {
        val lists = listOf(oneModule.copy(name = "  ")).listsToSave(emptyMap())

        assertEquals(stone, lists.baseList)
        assertTrue(lists.oneList)
    }
}
