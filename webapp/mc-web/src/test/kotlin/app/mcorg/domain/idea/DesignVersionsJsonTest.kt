package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesignVersionsJsonTest {

    private fun v(s: String) = MinecraftVersion.fromString(s)

    private val release = "app.mcorg.domain.model.minecraft.MinecraftVersion.Release"
    private val range = "app.mcorg.domain.model.minecraft.MinecraftVersionRange"

    /** Verbatim from `ideas.minecraft_version_range` on a fork of production, 2026-12-07: jsonb puts `type` last. */
    @Test
    fun `a lower-bounded row stored before MCO-454 reads as one as-published range`() {
        val stored = """{"from": {"type": "$release", "minor": 21, "patch": 1}, "type": "$range.LowerBounded"}"""
        assertEquals(
            DesignVersions.Some(listOf(VersionSpan(from = v("1.21.1"), to = null))),
            DesignVersionsJson.decode(stored),
        )
    }

    @Test
    fun `the other three legacy shapes read too`() {
        assertEquals(DesignVersions.All, DesignVersionsJson.decode("""{"type": "$range.Unbounded"}"""))
        assertEquals(
            DesignVersions.fromRange(MinecraftVersionRange.UpperBounded(v("1.19.4"))),
            DesignVersionsJson.decode("""{"to": {"type": "$release", "minor": 19, "patch": 4}, "type": "$range.UpperBounded"}"""),
        )
        assertEquals(
            DesignVersions.fromRange(MinecraftVersionRange.Bounded(v("1.19"), v("1.20.4"))),
            DesignVersionsJson.decode(
                """{"to": {"type": "$release", "minor": 20, "patch": 4}, "from": {"type": "$release", "minor": 19, "patch": 0}, "type": "$range.Bounded"}"""
            ),
        )
    }

    @Test
    fun `what is written reads back, ranges, qualifiers and note`() {
        val versions = DesignVersions.Some(
            listOf(VersionSpan(v("1.21"), null), VersionSpan(v("1.13"), v("1.20.6"), withChanges = true)),
            note = "Before 1.21 there is no crafter.",
        )
        assertEquals(versions, DesignVersionsJson.decode(DesignVersionsJson.encode(versions)))
        assertEquals(DesignVersions.All, DesignVersionsJson.decode(DesignVersionsJson.encode(DesignVersions.All)))
    }

    @Test
    fun `the stored shape names itself, not a package`() {
        assertEquals("""{"type":"all"}""", DesignVersionsJson.encode(DesignVersions.All))
    }

    @Test
    fun `a value that will not read is no answer, not an error`() {
        assertNull(DesignVersionsJson.decodeOrNull("""{"type": "something-else"}"""))
        assertNull(DesignVersionsJson.decodeOrNull(null))
    }
}
