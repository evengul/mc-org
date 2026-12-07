package app.mcorg.domain.model.idea

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesignVersionsTest {

    private fun v(s: String) = MinecraftVersion.fromString(s)
    private fun span(from: String?, to: String?, changes: Boolean = false) =
        VersionSpan(from?.let(::v), to?.let(::v), changes)

    /** MCO-439 finding 17: as published from 1.21, with changes from 1.13 to 1.20.6. */
    private val piglin = DesignVersions.Some(listOf(span("1.21", null), span("1.13", "1.20.6", changes = true)))

    @Test
    fun `a version in an as-published range fits as published`() {
        assertEquals(VersionFit.AS_PUBLISHED, piglin.fit(v("1.21.11")))
    }

    @Test
    fun `a version in a with-changes range fits with changes`() {
        assertEquals(VersionFit.WITH_CHANGES, piglin.fit(v("1.20.4")))
    }

    @Test
    fun `a version in no range is outside`() {
        assertEquals(VersionFit.OUTSIDE, piglin.fit(v("1.12.2")))
    }

    /** MCO-439 finding 8: 1.17 to 1.21.4, and 1.21.6 on. */
    @Test
    fun `a gap is outside`() {
        val gap = DesignVersions.Some(listOf(span("1.17", "1.21.4"), span("1.21.6", null)))
        assertEquals(VersionFit.OUTSIDE, gap.fit(v("1.21.5")))
        assertEquals(VersionFit.AS_PUBLISHED, gap.fit(v("1.21.4")))
        assertEquals(VersionFit.AS_PUBLISHED, gap.fit(v("1.21.6")))
    }

    @Test
    fun `where both kinds of range cover a version, as published wins`() {
        val overlapping = DesignVersions.Some(listOf(span("1.13", "1.21", changes = true), span("1.20", null)))
        assertEquals(VersionFit.AS_PUBLISHED, overlapping.fit(v("1.20.4")))
    }

    @Test
    fun `all versions fits everything as published`() {
        assertEquals(VersionFit.AS_PUBLISHED, DesignVersions.All.fit(v("1.12")))
    }

    @Test
    fun `the widest range spans every range whatever its qualifier`() {
        assertEquals(MinecraftVersionRange.LowerBounded(v("1.13")), piglin.widest())
        assertEquals(
            MinecraftVersionRange.Bounded(v("1.17"), v("1.21.4")),
            DesignVersions.Some(listOf(span("1.17", "1.20"), span("1.21", "1.21.4"))).widest(),
        )
        assertEquals(MinecraftVersionRange.Unbounded, DesignVersions.All.widest())
    }

    @Test
    fun `a range stored before MCO-454 is one as-published range`() {
        assertEquals(DesignVersions.All, DesignVersions.fromRange(MinecraftVersionRange.Unbounded))
        assertEquals(
            DesignVersions.Some(listOf(VersionSpan(from = v("1.19"), to = null))),
            DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(v("1.19"))),
        )
        assertEquals(
            DesignVersions.Some(listOf(VersionSpan(from = null, to = v("1.19")))),
            DesignVersions.fromRange(MinecraftVersionRange.UpperBounded(v("1.19"))),
        )
    }

    @Test
    fun `ranges that share an end overlap, ranges with a gap do not`() {
        assertTrue(span("1.17", "1.21.4").overlaps(span("1.21.3", null)))
        assertTrue(span("1.17", "1.21.4").overlaps(span("1.21.4", null)))
        assertFalse(span("1.17", "1.21.4").overlaps(span("1.21.5", null)))
        assertTrue(span(null, "1.18").overlaps(span("1.12", "1.13")))
    }
}
