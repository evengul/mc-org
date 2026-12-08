package app.mcorg.pipeline.idea.commonsteps

import app.mcorg.domain.model.idea.IdeaModeKind
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** MCO-802: once a design is built more than one way, the list that was there becomes the first way's. */
class BaseListOwnerTest {

    private val base = mapOf("minecraft:stone" to 64)
    private val fourModules = IdeaProductionModeInput("4 modules", emptyMap(), IdeaModeKind.BUILD_TIME, mapOf("minecraft:stone" to 256))
    private val running = IdeaProductionModeInput("Single module", mapOf("minecraft:cobblestone" to 1200))

    @Test
    fun `the first way takes the base list and becomes a way to build it`() {
        val owner = listOf(running, fourModules).giveBaseListToFirstWay(base)

        assertEquals("Single module", owner.wayName)
        assertEquals(running.copy(kind = IdeaModeKind.BUILD_TIME, requirements = base), owner.modes[0])
        assertEquals(fourModules, owner.modes[1])
    }

    @Test
    fun `a first way with no name is the first unused Way k`() {
        val wayOne = fourModules.copy(name = "Way 1")
        val owner = listOf(running.copy(name = "  "), wayOne).giveBaseListToFirstWay(base)

        assertEquals("Way 2", owner.wayName)
        assertEquals(listOf("Way 2", "Way 1"), owner.modes.map { it.name })
    }

    @Test
    fun `a first way that has a list of its own keeps it, and the base list becomes a way in front`() {
        val owner = listOf(fourModules).giveBaseListToFirstWay(base)

        assertEquals("Way 1", owner.wayName)
        assertEquals(listOf("Way 1", "4 modules"), owner.modes.map { it.name })
        assertEquals(listOf(base, fourModules.requirements), owner.modes.map { it.requirementsToStore })
    }

    @Test
    fun `ways that are all ways to run it leave the base list alone`() {
        val modes = listOf(running, running.copy(name = "Fast"))
        val owner = modes.giveBaseListToFirstWay(base)

        assertNull(owner.wayName)
        assertSame(modes, owner.modes)
    }

    @Test
    fun `an empty base list moves nothing`() {
        val modes = listOf(running, fourModules)
        val owner = modes.giveBaseListToFirstWay(emptyMap())

        assertNull(owner.wayName)
        assertSame(modes, owner.modes)
    }

    @Test
    fun `the way's name fits a file's variant`() {
        val owner = listOf(running.copy(name = "x".repeat(200)), fourModules).giveBaseListToFirstWay(base)

        assertEquals(120, owner.wayName!!.length)
        assertEquals(owner.wayName, owner.modes[0].name)
    }
}
