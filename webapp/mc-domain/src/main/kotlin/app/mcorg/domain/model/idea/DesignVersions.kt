package app.mcorg.domain.model.idea

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The versions a design works in (MCO-454): all of them, or a list of ranges. Not having chosen is
 * `null` on the design, not a value here, because sharing asks for an answer and "All versions" is
 * one (MCO-640).
 *
 * Exclusions ("1.17+ except 1.21.5") are not a shape of their own: a gap is two ranges.
 *
 * The serial names are explicit so stored rows do not depend on this class's package. Rows written
 * before MCO-454 hold a bare [MinecraftVersionRange]; the reader in mc-web reads both shapes.
 */
@Serializable
sealed interface DesignVersions {

    @Serializable
    @SerialName("all")
    data object All : DesignVersions

    /**
     * [note] is the design's one "What changes between versions": the changes a with-changes range
     * needs and why a gap exists. One per design, not one per range.
     */
    @Serializable
    @SerialName("some")
    data class Some(
        val ranges: List<VersionSpan>,
        val note: String? = null,
    ) : DesignVersions

    /**
     * How a design fits [version]. A version inside an as-published range is [VersionFit.AS_PUBLISHED]
     * even when a with-changes range covers it too: overlapping ranges are refused at sharing, and
     * until then the better answer wins.
     */
    fun fit(version: MinecraftVersion): VersionFit = when (this) {
        All -> VersionFit.AS_PUBLISHED
        is Some -> {
            val covering = ranges.filter { it.range.contains(version) }
            when {
                covering.any { !it.withChanges } -> VersionFit.AS_PUBLISHED
                covering.isNotEmpty() -> VersionFit.WITH_CHANGES
                else -> VersionFit.OUTSIDE
            }
        }
    }

    /**
     * One range spanning every version it works in, however it works there. Item search wants this:
     * a material a with-changes version needs is still a material of the design.
     */
    fun widest(): MinecraftVersionRange = when (this) {
        All -> MinecraftVersionRange.Unbounded
        is Some -> {
            val lowest = if (ranges.any { it.from == null }) null else ranges.mapNotNull { it.from }.minWithOrNull(versionOrder)
            val highest = if (ranges.any { it.to == null }) null else ranges.mapNotNull { it.to }.maxWithOrNull(versionOrder)
            when {
                ranges.isEmpty() -> MinecraftVersionRange.Unbounded
                lowest == null && highest == null -> MinecraftVersionRange.Unbounded
                lowest == null -> MinecraftVersionRange.UpperBounded(highest!!)
                highest == null -> MinecraftVersionRange.LowerBounded(lowest)
                else -> MinecraftVersionRange.Bounded(lowest, highest)
            }
        }
    }

    companion object {
        /** A design stored before MCO-454: one range, as published, no note. */
        fun fromRange(range: MinecraftVersionRange): DesignVersions = when (range) {
            MinecraftVersionRange.Unbounded -> All
            is MinecraftVersionRange.LowerBounded -> Some(listOf(VersionSpan(from = range.from, to = null)))
            is MinecraftVersionRange.UpperBounded -> Some(listOf(VersionSpan(from = null, to = range.to)))
            is MinecraftVersionRange.Bounded -> Some(listOf(VersionSpan(from = range.from, to = range.to)))
        }

        val versionOrder = Comparator<MinecraftVersion> { a, b -> a.compareTo(b) }
    }
}

/**
 * One range of a [DesignVersions.Some]. A null [from] is "up to [to]", which only rows stored
 * before MCO-454 carry; a null [to] is "the latest".
 */
@Serializable
data class VersionSpan(
    val from: MinecraftVersion? = null,
    val to: MinecraftVersion? = null,
    /** Works only after changes, which the design's note says. False is "as published". */
    val withChanges: Boolean = false,
) {
    val range: MinecraftVersionRange
        get() = when {
            from != null && to != null -> MinecraftVersionRange.Bounded(from, to)
            from != null -> MinecraftVersionRange.LowerBounded(from)
            to != null -> MinecraftVersionRange.UpperBounded(to)
            else -> MinecraftVersionRange.Unbounded
        }

    /** Whether the two share any version. Ends are inclusive, as [MinecraftVersionRange.contains]. */
    fun overlaps(other: VersionSpan): Boolean {
        val thisStartsBeforeOtherEnds = from == null || other.to == null || from <= other.to
        val otherStartsBeforeThisEnds = other.from == null || to == null || other.from <= to
        return thisStartsBeforeOtherEnds && otherStartsBeforeThisEnds
    }
}

enum class VersionFit { AS_PUBLISHED, WITH_CHANGES, OUTSIDE }
