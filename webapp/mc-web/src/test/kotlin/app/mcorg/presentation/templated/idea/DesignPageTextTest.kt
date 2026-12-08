package app.mcorg.presentation.templated.idea

import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class DesignPageTextTest {

    private fun v(s: String) = MinecraftVersion.fromString(s)

    @Test
    fun `works in reads the range the way a player says it`() {
        assertEquals("1.21 and later", worksInText(DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(v("1.21")))))
        assertEquals("1.21.9 and later", worksInText(DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(v("1.21.9")))))
        assertEquals("1.20 and earlier", worksInText(DesignVersions.fromRange(MinecraftVersionRange.UpperBounded(v("1.20")))))
        assertEquals("1.20 to 1.21.4", worksInText(DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.20"), v("1.21.4")))))
        assertEquals("1.21.4", worksInText(DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.21.4"), v("1.21.4")))))
        assertEquals("All versions", worksInText(DesignVersions.fromRange(MinecraftVersionRange.Unbounded)))
    }

    @Test
    fun `the import hint names the versions the world list is filtered on`() {
        assertEquals("Lists the worlds you run on 1.21 or later.", importHintText(DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(v("1.21")))))
        assertEquals("Lists the worlds you run.", importHintText(DesignVersions.fromRange(MinecraftVersionRange.Unbounded)))
    }

    /** MCO-774: a reader of a world-shared design is offered only the worlds it is shared with. */
    @Test
    fun `the import hint says when the list is narrowed to the worlds a design is shared with`() {
        assertEquals(
            "Lists the worlds you run that it is shared with, on 1.21 or later.",
            importHintText(DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(v("1.21"))), limitedToShares = true),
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
        assertEquals("Lists the worlds you run.", importHintText(null))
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

    // --- MCO-454: several ranges, with changes, and the note ------------------------------------

    private fun span(from: String?, to: String?, changes: Boolean = false) =
        VersionSpan(from?.let(::v), to?.let(::v), changes)

    /** MCO-439 finding 17, the canvas's R2: as published from 1.21, with changes from 1.13. */
    private val piglin = DesignVersions.Some(
        listOf(span("1.21", null), span("1.13", "1.20.6", changes = true)),
        note = "Before 1.21 there is no crafter.",
    )

    @Test
    fun `works in is one line per range, a with-changes one marked`() {
        assertEquals(
            listOf(WorksInLine("1.21 and later"), WorksInLine("1.13 to 1.20.6, with changes", withChanges = true)),
            worksInLines(piglin),
        )
    }

    @Test
    fun `the import hint names the whole span, and where the changes are needed`() {
        assertEquals("Lists the worlds you run. A world marked “with changes” needs the changes described above.", importHintText(piglin))
    }

    /** Review finding: there is no note above to point at until its author writes one. */
    @Test
    fun `with no note, the hint does not point at one`() {
        assertEquals(
            "Lists the worlds you run. A world marked “with changes” needs changes to work.",
            importHintText(piglin.copy(note = null)),
        )
    }

    /** Review finding, seen in /verify: 26.1 is the release after 1.21.11, not a gap. */
    @Test
    fun `the new numbering follows on from the last 1-x release`() {
        val across = DesignVersions.Some(listOf(span("26.1", null), span("1.13", "1.21.11", changes = true)), note = "n")
        assertEquals("Lists the worlds you run. A world marked “with changes” needs the changes described above.", importHintText(across))
    }

    /** Owner, 2026-12-08: no world is on a version before 1.18, so a From below it says nothing. */
    @Test
    fun `versions no world can be on are left out of the hint`() {
        assertEquals("Lists the worlds you run on 1.20.6 or earlier.", importHintText(DesignVersions.Some(listOf(span("1.13", "1.20.6")))))
        assertEquals("Lists the worlds you run on 1.18 or later.", importHintText(DesignVersions.Some(listOf(span("1.18", null)))))
        assertEquals(
            "Lists the worlds you run on 1.21 or later.",
            importHintText(DesignVersions.Some(listOf(span("1.13", "1.17"), span("1.21", null)))),
            "a range wholly before 1.18 holds no world",
        )
        assertEquals(
            "Lists the worlds you run on 1.21 or later.",
            importHintText(DesignVersions.Some(listOf(span("1.13", "1.17", changes = true), span("1.21", null)), note = "n")),
            "no listed world can carry the mark",
        )
    }

    @Test
    fun `a gap is named as two spans in the import hint`() {
        val gap = DesignVersions.Some(listOf(span("1.17", "1.21.4"), span("1.21.6", null)))
        assertEquals("Lists the worlds you run on 1.21.4 or earlier, or on 1.21.6 or later.", importHintText(gap))
    }

    @Test
    fun `a with-changes range above the published one is pointed at the same way`() {
        val later = DesignVersions.Some(listOf(span("1.18", "1.20.6"), span("1.21", null, changes = true)), note = "n")
        assertEquals("Lists the worlds you run on 1.18 or later. A world marked “with changes” needs the changes described above.", importHintText(later))
    }

    @Test
    fun `the card's short form lists every range and no note`() {
        assertEquals("1.21+, 1.13–1.20.6 with changes", piglin.short())
        assertEquals("1.17–1.21.4, 1.21.6+", DesignVersions.Some(listOf(span("1.17", "1.21.4"), span("1.21.6", null))).short())
    }

    /** The card's short form for every range stored before MCO-454, as it read then. */
    @Test
    fun `the card's short form reads legacy ranges as before`() {
        assertEquals("1.21+", DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(v("1.21"))).short())
        assertEquals("up to 1.21", DesignVersions.fromRange(MinecraftVersionRange.UpperBounded(v("1.21"))).short())
        assertEquals("1.20–1.21.4", DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.20"), v("1.21.4"))).short())
        assertEquals("1.21.4–1.21.4", DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.21.4"), v("1.21.4"))).short())
        assertEquals("any version", DesignVersions.fromRange(MinecraftVersionRange.Unbounded).short())
    }

    @Test
    fun `the import hint reads legacy ranges as before`() {
        assertEquals("Lists the worlds you run on 1.20 or earlier.", importHintText(DesignVersions.fromRange(MinecraftVersionRange.UpperBounded(v("1.20")))))
        assertEquals("Lists the worlds you run on 1.20 to 1.21.4.", importHintText(DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.20"), v("1.21.4")))))
        assertEquals("Lists the worlds you run on 1.21.4.", importHintText(DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.21.4"), v("1.21.4")))))
    }

    @Test
    fun `what it dupes reads as the facts row and the import sentence say it`() {
        assertEquals("Blocks", dupesText(tnt = false, blocks = true))
        assertEquals("TNT and blocks", dupesText(tnt = true, blocks = true))
        assertEquals(null, dupesText(tnt = false, blocks = false))
        assertEquals("blocks", dupesPhrase(tnt = false, blocks = true))
        assertEquals("TNT", dupesPhrase(tnt = true, blocks = false))
    }

    @Test
    fun `a design with ranges that need fixing says so in the same sentence`() {
        assertEquals(
            "Before it can be shared, it needs version ranges that don't overlap and a note on what changes between versions.",
            sharingNeedsSentence(listOf(SharingNeed.VERSION_OVERLAP, SharingNeed.VERSION_NOTE)),
        )
    }

    @Test
    fun `the designs page keeps its duping filter in links, and says it in empty copy`() {
        val filters = app.mcorg.pipeline.idea.DesignFilters(
            category = app.mcorg.domain.model.idea.IdeaCategory.FARM,
            duping = app.mcorg.pipeline.idea.DupingFilter.NO_BLOCK_DUPING,
        )
        assertEquals("/designs?category=FARM&duping=no-block-duping", designsHref(filters))
        assertEquals("in Farm, without block duping", filters.scope())
        assertEquals(null, app.mcorg.pipeline.idea.DesignFilters().scope())
    }
}
