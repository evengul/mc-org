package app.mcorg.pipeline.idea.source

import app.mcorg.config.AppConfig
import app.mcorg.config.RedenMcApiConfig
import app.mcorg.config.RedenMcStaticApiConfig
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.logging.redacted
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.head.FetchBudget
import app.mcorg.pipeline.minecraftfiles.GetSupportedVersionsStep
import app.mcorg.storage.FileKind
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Duration
import java.time.Instant

/**
 * RedenMC (redenmc.com), a free Litematica library for technical players: the first [DesignSource]
 * (MCO-845). Its owner answered on 2026-12-12: the public API is fine to use and stays undocumented,
 * `https://app.seam.gg/` is on its image host's Referer whitelist, and images are to be copied rather
 * than shown from its server, because RedenMC pays for that traffic. Downloads stay on RedenMC's own
 * page: authors earn only from downloads there.
 *
 * Every call goes through [app.mcorg.config.ApiProvider], to two hosts only — the configured API and
 * image bases — with a short timeout and a budget across all players ([budget]). A response that
 * ended on another host after a redirect is refused. RedenMC's files are never fetched: the image
 * check admits `/hashed/` images, and the files live under another path of the same host.
 */
object RedenMc : DesignSource {
    private val logger = LoggerFactory.getLogger(RedenMc::class.java)

    override val name = "RedenMC"
    override val logoPath = "/static/images/sources/redenmc.png"

    /** What a search lists: enough to find a design by name, few enough to keep the form in reach. RedenMC's own cap is 100. */
    private const val SEARCH_PAGE_SIZE = 10

    /** A player is waiting on every call, so a source that is slow has failed. */
    private const val TIMEOUT_MS = 8_000L

    /** Calls to RedenMC across every player. A person searching makes a few a minute; this bounds a loop. */
    internal var budget = FetchBudget(limit = 120, window = Duration.ofMinutes(1))

    /** A design's key, as it appears in its page's URL: a slug or a UUID. Held to this before it reaches a URL path. */
    private val KEY = Regex("[A-Za-z0-9_-]{1,100}")

    /** Pages under /litematica/ that are not designs. */
    private val NOT_DESIGNS = setOf("edit", "review", "earning", "earning-dashboard", "index")

    private val PAGE_HOSTS = setOf("redenmc.com", "www.redenmc.com")

    /** The image paths a design's preview is under. Its files are under another path, which this never admits. */
    private val PREVIEW_PATH = Regex("/hashed/[0-9a-f]{32}\\.(png|jpe?g|webp)")
    private const val STATIC_HOST = "static.redenmc.com"

    /** The Referer RedenMC whitelisted. Fixed, so a local or preview deploy is let in as production is. */
    private const val REFERER = "https://app.seam.gg/"

    override fun keyOf(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "https" && uri.scheme != "http") return null
        if (uri.host?.lowercase() !in PAGE_HOSTS) return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        // A locale in front ("/en/litematica/…") is read past, should the site ever add one.
        val rest = if (segments.firstOrNull()?.matches(Regex("[a-z]{2}([_-][A-Za-z]{2})?")) == true && segments.getOrNull(1) == "litematica") segments.drop(1) else segments
        if (rest.size != 2 || rest[0] != "litematica") return null
        val key = rest[1]
        return key.takeIf { KEY.matches(it) && it !in NOT_DESIGNS }
    }

    override fun pageUrl(key: String) = "https://redenmc.com/litematica/$key"

    override suspend fun search(query: String): Result<AppFailure, List<SourceHit>> {
        val q = query.trim().take(100)
        if (q.isEmpty()) return Result.success(emptyList())
        return getJson(RedenMcApiConfig.searchUrl(q, SEARCH_PAGE_SIZE)).flatMap { body ->
            RedenMcApiConfig.getProvider().deserializeJson<RedenMcList>(body)
        }.map { list -> list.d.filter { KEY.matches(it.key) }.map { it.toHit() } }
    }

    override suspend fun design(key: String): Result<AppFailure, SourceDesign> {
        if (!KEY.matches(key)) return Result.failure(AppFailure.ApiError.HttpError(404, null))
        return getJson(RedenMcApiConfig.designUrl(key)).flatMap { body ->
            RedenMcApiConfig.getProvider().deserializeJson<RedenMcList>(body)
        }.flatMap { list ->
            val design = list.d.firstOrNull { it.key == key } ?: return@flatMap Result.failure(AppFailure.ApiError.HttpError(404, null))
            Result.success(design.toSourceDesign(GetSupportedVersionsStep.getSupportedVersions()))
        }
    }

    override fun isPreviewImage(url: String): Boolean = previewPathOf(url) != null

    private fun previewPathOf(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host != STATIC_HOST || uri.rawQuery != null || uri.rawFragment != null) return null
        return uri.path?.takeIf { PREVIEW_PATH.matches(it) }
    }

    override suspend fun previewImage(url: String): Result<AppFailure, ByteArray> {
        val path = previewPathOf(url) ?: return Result.failure(AppFailure.ApiError.UnknownError)
        if (!budget.tryAcquire(Instant.now())) return Result.failure(AppFailure.ApiError.RateLimitExceeded)
        val max = FileKind.IMAGE.maxBytes
        val fetched = RedenMcStaticApiConfig.getProvider().request<Unit, ByteArray?>(
            HttpMethod.Get,
            RedenMcStaticApiConfig.imageUrl(path),
            headerBuilder = { builder, _ -> builder.limits(); builder.header(HttpHeaders.Referrer, REFERER) },
            resultMapper = { response ->
                val declared = response.contentLength()
                when {
                    !response.isFrom(AppConfig.redenMcStaticBaseUrl) -> null
                    declared != null && declared > max -> null
                    else -> response.bodyAsChannel().readRemaining(max + 1).readByteArray().takeIf { it.size <= max }
                }
            },
        ).process(Unit)
        return when (fetched) {
            is Result.Failure -> fetched
            is Result.Success -> fetched.value?.let { Result.success(it) } ?: run {
                logger.warn("Refused a RedenMC preview image: too large, or answered from another host")
                Result.failure(AppFailure.ApiError.UnknownError)
            }
        }
    }

    /** One API call's body, within the budget and the timeout, and only from the configured API host. */
    private suspend fun getJson(url: String): Result<AppFailure.ApiError, String> {
        if (!budget.tryAcquire(Instant.now())) return Result.failure(AppFailure.ApiError.RateLimitExceeded)
        val fetched = RedenMcApiConfig.getProvider().request<Unit, String?>(
            HttpMethod.Get,
            url,
            headerBuilder = { builder, _ -> builder.limits() },
            resultMapper = { response -> if (response.isFrom(AppConfig.redenMcApiBaseUrl)) response.bodyAsText() else null },
        ).process(Unit)
        return when (fetched) {
            is Result.Failure -> fetched
            is Result.Success -> fetched.value?.let { Result.success(it) } ?: run {
                logger.warn("Refused a RedenMC answer that came from another host after a redirect")
                Result.failure(AppFailure.ApiError.UnknownError)
            }
        }
    }

    private fun HttpRequestBuilder.limits() {
        timeout {
            requestTimeoutMillis = TIMEOUT_MS
            socketTimeoutMillis = TIMEOUT_MS
        }
    }

    /** Whether the answer came from [baseUrl]'s host, after any redirect the client followed. */
    private fun HttpResponse.isFrom(baseUrl: String): Boolean =
        runCatching { URI(baseUrl).host }.getOrNull()?.equals(request.url.host, ignoreCase = true) == true
}

/** RedenMC's list envelope: search answers with many designs in `d`, a design's details with one. */
@Serializable
internal data class RedenMcList(val d: List<RedenMcDesign> = emptyList())

/**
 * One design as RedenMC's API describes it. Every field but the key may be missing: the API is
 * undocumented, and a search hit leaves out `original` where a design's details carry it as false.
 * Upstream content, so its text is redacted from `toString`.
 */
@Serializable
internal data class RedenMcDesign(
    val key: String,
    val name: String = "",
    val type: String? = null,
    val author: RedenMcAuthor? = null,
    val versions: List<String>? = null,
    val downloads: Long? = null,
    /** Missing reads as "not original": the uploader is never credited as designer on a guess. */
    val original: Boolean? = null,
    val description: String? = null,
    val link: String? = null,
    val imageUrl: String? = null,
    val images: List<String>? = null,
    val featureTags: List<RedenMcTag>? = null,
) {
    override fun toString() =
        "RedenMcDesign(key=$key, name=${redacted(name)}, type=$type, versions=$versions, original=$original, description=${redacted(description)})"
}

@Serializable
internal data class RedenMcAuthor(val username: String? = null) {
    override fun toString() = "RedenMcAuthor(username=${redacted(username)})"
}

@Serializable
internal data class RedenMcTag(val tag: String = "")

internal fun RedenMcDesign.toHit() = SourceHit(
    key = key,
    name = name.trim(),
    uploader = author?.username?.trim()?.takeIf { it.isNotEmpty() },
    versions = versions.orEmpty(),
    downloads = downloads?.toInt(),
)

/**
 * What the design form fills in from a RedenMC design. An original design is credited to its
 * uploader. One RedenMC marks as not original is credited to the designer its description names,
 * or to nobody known, and its uploader gets a credit of their own.
 */
internal fun RedenMcDesign.toSourceDesign(known: List<MinecraftVersion.Release>): SourceDesign {
    val uploader = author?.username?.trim()?.takeIf { it.isNotEmpty() }
    val text = description?.trim()?.takeIf { it.isNotEmpty() }?.take(DESCRIPTION_MAX)
    val isOriginal = original == true
    val author: Author = when {
        isOriginal && uploader != null -> Author.SingleAuthor(uploader)
        else -> namedDesigners(text).let { names ->
            when (names.size) {
                0 -> Author.Unknown
                1 -> Author.SingleAuthor(names.single())
                else -> Author.Team(names.mapIndexed { order, name -> Author.TeamAuthor(name, order, "", emptyList()) })
            }
        }
    }
    return SourceDesign(
        source = RedenMc,
        key = key,
        name = name.trim().take(NAME_MAX),
        description = text,
        author = author,
        credits = if (!isOriginal && uploader != null) listOf(DesignCredit(uploadCreditRole(RedenMc), listOf(uploader))) else emptyList(),
        versions = designVersionsOf(versions.orEmpty(), known),
        category = IdeaCategory.FARM.takeIf { isFarm() },
        references = listOfNotNull(link?.trim()?.takeIf(::isWebLink)),
        previewImageUrl = (listOfNotNull(imageUrl) + images.orEmpty()).firstOrNull(RedenMc::isPreviewImage),
    )
}

/** As the design form's fields allow. */
private const val NAME_MAX = 100
private const val DESCRIPTION_MAX = 5000

/** A farm by its tags ("iron_farm") or its name. Anything else is left for the player to choose. */
private fun RedenMcDesign.isFarm(): Boolean =
    featureTags.orEmpty().any { it.tag.endsWith("_farm") || it.tag == "farm" } || Regex("\\bfarm\\b", RegexOption.IGNORE_CASE).containsMatchIn(name)

private fun isWebLink(url: String): Boolean = runCatching {
    val uri = URI(url)
    (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

private val DESIGNER_HEADING = Regex("""^[#*\s]*designers?[*:：\s]*$""", RegexOption.IGNORE_CASE)
private val DESIGNER_INLINE = Regex("""^[#*\-\s]*(?:designers?|designed by)\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE)
private val MINECRAFT_NAME = Regex("[A-Za-z0-9_.]{2,32}")

/**
 * The designers a description names, the way archive posts write them: a "Designer" heading with
 * the names on the next line ("## Designer" / "- @Hydrogen_PDC"), or "Designer: @Hydrogen_PDC" on
 * one line. A note in brackets ("(aka @Hexatron)") is left out. Nothing found is an empty list,
 * never a guess.
 */
internal fun namedDesigners(description: String?): List<String> {
    if (description == null) return emptyList()
    val lines = description.replace("\r\n", "\n").split('\n')
    for ((i, line) in lines.withIndex()) {
        // A line that names nobody ("Designer: see the credits") leaves the rest to be read.
        DESIGNER_INLINE.matchEntire(line.trim())?.let { match -> namesIn(match.groupValues[1]).takeIf { it.isNotEmpty() }?.let { return it } }
        if (DESIGNER_HEADING.matches(line.trim())) {
            val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() } ?: return emptyList()
            return namesIn(next)
        }
    }
    return emptyList()
}

private fun namesIn(line: String): List<String> =
    line.replace("*", " ").trim().removePrefix("-").replace(Regex("\\([^)]*\\)"), " ")
        .split(Regex(",|&|\\band\\b"))
        .map { it.trim().removePrefix("@").trim() }
        .filter { MINECRAFT_NAME.matches(it) }
        .distinct()
