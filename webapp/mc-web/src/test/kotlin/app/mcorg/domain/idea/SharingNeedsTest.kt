package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** MCO-454: what a list of ranges adds to MCO-640's sharing list. */
class SharingNeedsTest {

    private fun v(s: String) = MinecraftVersion.fromString(s)
    private fun span(from: String, to: String?, changes: Boolean = false) = VersionSpan(v(from), to?.let(::v), changes)

    @Test
    fun `overlapping ranges are a need, and name the later one second`() {
        val first = span("1.17", "1.21.4")
        val second = span("1.21.3", null)
        val versions = DesignVersions.Some(listOf(second, first))
        assertEquals(first to second, versions.firstOverlap())
        assertEquals(listOf(SharingNeed.VERSION_OVERLAP), sharingNeeds(hasMaterials = true, versions = versions, hasCredit = true, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false))
    }

    @Test
    fun `a gap is not an overlap`() {
        assertNull(DesignVersions.Some(listOf(span("1.17", "1.21.4"), span("1.21.6", null))).firstOverlap())
    }

    @Test
    fun `a with-changes range needs the note`() {
        val noNote = DesignVersions.Some(listOf(span("1.21", null), span("1.13", "1.20.6", changes = true)), note = "  ")
        assertEquals(listOf(SharingNeed.VERSION_NOTE), sharingNeeds(hasMaterials = true, versions = noNote, hasCredit = true, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false))
        assertEquals(emptyList(), sharingNeeds(hasMaterials = true, versions = noNote.copy(note = "Swap the crafter."), hasCredit = true, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false))
    }

    @Test
    fun `as-published ranges need no note`() {
        assertEquals(emptyList(), sharingNeeds(true, DesignVersions.Some(listOf(span("1.17", null))), true, true, false, false, false))
    }

    @Test
    fun `the needs read in the list's order`() {
        val both = DesignVersions.Some(listOf(span("1.17", null, changes = true), span("1.18", null)))
        assertEquals(
            listOf(SharingNeed.MATERIALS, SharingNeed.VERSION_OVERLAP, SharingNeed.VERSION_NOTE, SharingNeed.CREDIT),
            sharingNeeds(hasMaterials = false, versions = both, hasCredit = false, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false),
        )
    }
}
