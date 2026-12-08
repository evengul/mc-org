package app.mcorg.presentation.templated.idea

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class DesignPageTextTest {

    private fun v(s: String) = MinecraftVersion.fromString(s)

    @Test
    fun `works in reads the range the way a player says it`() {
        assertEquals("1.21 and later", worksInText(MinecraftVersionRange.LowerBounded(v("1.21"))))
        assertEquals("1.21.9 and later", worksInText(MinecraftVersionRange.LowerBounded(v("1.21.9"))))
        assertEquals("1.20 and earlier", worksInText(MinecraftVersionRange.UpperBounded(v("1.20"))))
        assertEquals("1.20 to 1.21.4", worksInText(MinecraftVersionRange.Bounded(v("1.20"), v("1.21.4"))))
        assertEquals("1.21.4", worksInText(MinecraftVersionRange.Bounded(v("1.21.4"), v("1.21.4"))))
        assertEquals("All versions", worksInText(MinecraftVersionRange.Unbounded))
    }

    @Test
    fun `the import hint names the versions the world list is filtered on`() {
        assertEquals("Worlds you run, on 1.21 or later.", importHintText(MinecraftVersionRange.LowerBounded(v("1.21"))))
        assertEquals("Worlds you run.", importHintText(MinecraftVersionRange.Unbounded))
    }

    /** MCO-774: a reader of a world-shared design is offered only the worlds it is shared with. */
    @Test
    fun `the import hint says when the list is narrowed to the worlds a design is shared with`() {
        assertEquals(
            "Worlds it is shared with that you run, on 1.21 or later.",
            importHintText(MinecraftVersionRange.LowerBounded(v("1.21")), limitedToShares = true),
        )
    }

    @Test
    fun `the delete sentence counts what goes and leaves out zeros`() {
        assertEquals(
            "Its 46 materials and 1 output go with it. The 1 project imported from it stays in its world.",
            designDeletionSentence(materials = 46, outputs = 1, importedProjects = 1),
        )
        assertEquals("Its 51 materials and 13 outputs go with it.", designDeletionSentence(51, 13, 0))
        assertEquals("Its 1 material goes with it.", designDeletionSentence(1, 0, 0))
        assertEquals("Its 2 outputs go with it.", designDeletionSentence(0, 2, 0))
        assertEquals(
            "Nothing else goes with it. The 3 projects imported from it stay in their worlds.",
            designDeletionSentence(0, 0, 3),
        )
    }

    @Test
    fun `a range not chosen yet says so, and imports into any world`() {
        assertEquals("Not chosen yet", worksInText(null))
        assertEquals("Worlds you run.", importHintText(null))
    }

    @Test
    fun `what sharing still needs is one sentence`() {
        assertEquals("Before it can be shared, it needs a version range.", sharingNeedsSentence(listOf(SharingNeed.VERSION_RANGE)))
        assertEquals(
            "Before it can be shared, it needs a material list, a version range and who made it.",
            sharingNeedsSentence(listOf(SharingNeed.MATERIALS, SharingNeed.VERSION_RANGE, SharingNeed.CREDIT)),
        )
        assertEquals(
            "Before it can be shared, it needs who made it and rates that use no more of an item than it makes.",
            sharingNeedsSentence(listOf(SharingNeed.CREDIT, SharingNeed.RATES)),
        )
    }
}
