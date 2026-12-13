package app.mcorg.pipeline.idea.source

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.logging.redacted
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure

/*
 * "Add a design from a source" (MCO-845): a library that already hosts a design's file, searched
 * from Seam's design form, so a player picks a design there instead of typing it in again. The
 * source keeps the file and Seam adds what the source has no place for: materials, rates, the plan.
 *
 * Each library is one [DesignSource]. RedenMC is the first and, today, the only one; Storage Catalog
 * or another library would be a second adapter in [DesignSources], not a second feature. Everything
 * above this interface — the search box, picking, a pasted link, the credit on the design page — is
 * shared and knows no library by name.
 *
 * A source is called only while a player searches or picks, and once more when the design is first
 * saved, for its preview image. A design page never calls one: what it shows about the source comes
 * from the saved Source link alone ([DesignSources.forUrl]).
 */
interface DesignSource {
    /** The library's own name, as its credit on the design page shows it: "RedenMC". */
    val name: String

    /** Seam's copy of the library's logo, under /static, never the library's own server. */
    val logoPath: String

    /** The key of the design at [url] when it is one of this library's design pages, otherwise null. */
    fun keyOf(url: String): String?

    /** The design page for [key]: what the Source field holds, and where its download is. */
    fun pageUrl(key: String): String

    /** Designs whose name matches [query], best first. Failures are the source's, never the form's. */
    suspend fun search(query: String): Result<AppFailure, List<SourceHit>>

    /** Everything the source says about one design. An unknown key is a failure, like any other. */
    suspend fun design(key: String): Result<AppFailure, SourceDesign>

    /**
     * Whether [url] is an image this source lets Seam copy once. The URL reaches the save as a form
     * field, so it is user input: an adapter admits only its own image paths, never its files.
     */
    fun isPreviewImage(url: String): Boolean

    /** The preview image's bytes, fetched once when the design is first saved. */
    suspend fun previewImage(url: String): Result<AppFailure, ByteArray>
}

/** Every library a design can come from. A second source is one more entry here. */
object DesignSources {
    val all: List<DesignSource> get() = listOf(RedenMc)

    /** The library whose design page [url] is, or null. Reads the link only: no call is made. */
    fun forUrl(url: String?): DesignSource? = url?.let { u -> all.firstOrNull { it.keyOf(u) != null } }

    /** The source a form names by [name], as the search posts it. */
    fun named(name: String?): DesignSource? = all.firstOrNull { it.name.equals(name, ignoreCase = true) }
}

/** One search result, as the form lists it: text only, so the player's browser never loads the source's images. */
data class SourceHit(
    val key: String,
    val name: String,
    val uploader: String?,
    /** As the source writes them: "1.17.x", "26.x". */
    val versions: List<String>,
    val downloads: Int?,
) {
    override fun toString() = "SourceHit(key=$key, name=${redacted(name)}, uploader=${redacted(uploader)}, versions=$versions, downloads=$downloads)"
}

/**
 * A design as a source describes it, already in Seam's terms: what the design form fills in when a
 * player picks it. Null fields are what the source does not say, and the form leaves them unanswered.
 */
data class SourceDesign(
    val source: DesignSource,
    val key: String,
    val name: String,
    /** Markdown, as the source wrote it; the page renders it with the description renderer (MCO-839). */
    val description: String?,
    val author: Author?,
    /** "Uploaded to RedenMC: <username>" for a design its uploader did not make (MCO-837). */
    val credits: List<DesignCredit>,
    val versions: DesignVersions?,
    val category: IdeaCategory?,
    /** A video or post about it, for the design's reference links. */
    val references: List<String>,
    /** The image to copy into Seam's own store on the first save; null when the source has none. */
    val previewImageUrl: String?,
) {
    val pageUrl: String get() = source.pageUrl(key)

    override fun toString() =
        "SourceDesign(source=${source.name}, key=$key, name=${redacted(name)}, description=${redacted(description)}, " +
            "author=<redacted>, credits=${credits.size}, versions=$versions, category=$category, references=${references.size})"
}

/**
 * The versions a source lists, as one range of Seam's: from the oldest it names to the newest, or
 * to "the latest" when it names the newest series Seam knows. "1.17.x" is the 1.17 series, "26.x"
 * the 26 series, "1.19.3" itself. Null when it lists none, or one Seam cannot read: an unanswered
 * Works in is better than a guessed one.
 */
fun designVersionsOf(listed: List<String>, known: List<MinecraftVersion.Release>): DesignVersions? {
    if (listed.isEmpty()) return null
    val spans = listed.map { token -> listedSpan(token.trim(), known) ?: return null }
    val from = spans.minOf { it.first }
    val latest = known.maxWithOrNull(DesignVersions.versionOrder)
    // Open-ended when any token is a series that holds the newest version Seam knows.
    val toLatest = latest != null && spans.any { it.series != null && it.series.contains(latest) }
    val to = if (toLatest) null else spans.maxOf { it.second }
    return DesignVersions.Some(listOf(VersionSpan(from = from, to = to)))
}

private data class Series(val parts: List<Int>) {
    fun contains(version: MinecraftVersion.Release): Boolean =
        if (parts.size == 1) version.major == parts[0] else version.major == parts[0] && version.minor == parts[1]
}

private data class ListedSpan(val first: MinecraftVersion.Release, val second: MinecraftVersion.Release, val series: Series?)

private operator fun MinecraftVersion.Release.compareTo(other: MinecraftVersion.Release): Int =
    DesignVersions.versionOrder.compare(this, other)

private fun maxOf(a: MinecraftVersion.Release, b: MinecraftVersion.Release) = if (a >= b) a else b

private fun List<ListedSpan>.minOf(pick: (ListedSpan) -> MinecraftVersion.Release) =
    map(pick).minWith(DesignVersions.versionOrder)

private fun List<ListedSpan>.maxOf(pick: (ListedSpan) -> MinecraftVersion.Release) =
    map(pick).reduce(::maxOf)

private val SERIES = Regex("""(\d{1,2})(?:\.(\d{1,2}))?\.x""")
private val RELEASE = Regex("""\d{1,2}\.\d{1,2}(\.\d{1,2})?""")

/** The oldest and newest version [token] covers, and its series when it is one. */
private fun listedSpan(token: String, known: List<MinecraftVersion.Release>): ListedSpan? {
    SERIES.matchEntire(token)?.let { match ->
        val parts = listOfNotNull(match.groupValues[1].toInt(), match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt())
        val series = Series(parts)
        val inSeries = known.filter(series::contains)
        // A series Seam knows no version of starts at its first release: 1.12.0, or 26.1 for a year.
        val fallback = if (parts.size == 2) MinecraftVersion.Release(parts[0], parts[1], 0)
            else MinecraftVersion.Release(parts[0], 1, 0)
        val first = inSeries.minWithOrNull(DesignVersions.versionOrder) ?: fallback
        val last = inSeries.maxWithOrNull(DesignVersions.versionOrder) ?: fallback
        return ListedSpan(first, last, series)
    }
    if (RELEASE.matches(token)) {
        val release = runCatching { MinecraftVersion.Release.fromString(token) }.getOrNull() ?: return null
        return ListedSpan(release, release, null)
    }
    return null
}
