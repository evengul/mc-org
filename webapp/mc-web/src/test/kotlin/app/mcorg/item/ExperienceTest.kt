package app.mcorg.item

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MCO-834: experience as an output a design can list, in points per hour. */
class ExperienceTest {

    @Test
    fun `players find it by the name and by xp`() {
        listOf("ex", "exp", "Experience", " experi ", "xp", "XP").forEach {
            assertTrue(Experience.matchesSearch(it), "'$it' should offer Experience")
        }
    }

    @Test
    fun `an item search does not drag it in`() {
        listOf("", "e", "ice", "bottle", "experience bottle", "x").forEach {
            assertFalse(Experience.matchesSearch(it), "'$it' should not offer Experience")
        }
    }

    @Test
    fun `the id is not a game id, so no catalog lookup can find it by accident`() {
        assertFalse(Experience.ID.startsWith("minecraft:"))
    }

    @Test
    fun `the rate reads in points, not items`() {
        assertEquals("100,000 points / hour", Experience.rateText(100_000))
    }

    @Test
    fun `the level equivalent is 1,395 points to level 30`() {
        // 1,395 points an hour is one 0 → 30 an hour.
        assertEquals("0 → 30 every 60 min", Experience.levelEquivalent(1_395))
        // The guardian farm's 100k: 1,395 × 60 / 100,000 = 0.84 min.
        assertEquals("0 → 30 in under a minute", Experience.levelEquivalent(100_000))
        assertEquals("0 → 30 every 7 min", Experience.levelEquivalent(12_000))
        assertEquals("0 → 30 every 3 hours", Experience.levelEquivalent(500))
        assertNull(Experience.levelEquivalent(0))
    }
}
