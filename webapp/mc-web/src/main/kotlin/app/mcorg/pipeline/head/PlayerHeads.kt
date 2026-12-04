package app.mcorg.pipeline.head

import app.mcorg.config.MojangTexturesApiConfig
import app.mcorg.domain.model.user.MinecraftProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.config.OutboundHttp
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.net.URI
import java.time.Duration
import java.time.Instant

/** What `player_heads` holds for one player. [png] is the finished head, null until one has been made. */
class StoredHead(
    val skinUrl: String,
    val png: ByteArray?,
    /** The skin [png] was made from. Differs from [skinUrl] when the player has changed skin since. */
    val headSkinUrl: String?,
    val attemptedAt: Instant?,
) {
    /** Changes whenever the image does (skin URLs are content-addressed), so a browser never keeps an old head. */
    val version: String get() = (headSkinUrl ?: "").substringAfterLast('/').take(16)
}

/**
 * A player's head (MCO-722), drawn lazily from the skin URL the sign-in recorded.
 *
 * The source is the player's own Minecraft profile, read at sign-in with their own token
 * ([RecordSkinUrlStep]); the only host this class ever calls is Mojang's texture host, for a skin
 * URL that profile named. [headFor] runs when a page asks for the head, never in the page render.
 * It fetches only when the stored head was not made from the stored skin URL. Skin URLs are
 * content-addressed, so "same URL" means "same skin" and nothing is ever refreshed on a timer.
 *
 * Outbound calls are bounded three ways: by that URL comparison (one fetch per skin), by
 * [RETRY_AFTER] after a failed attempt (a texture host that is down costs one call an hour per
 * player, not one per page view), and across all players by [budget]. A call refused by the budget
 * records nothing, so the next view tries again.
 */
class PlayerHeads(
    private val fetchHead: Step<String, AppFailure, ByteArray> = FetchSkinHeadStep,
    private val clock: () -> Instant = Instant::now,
    private val budget: FetchBudget = FetchBudget.default,
) {
    /** A fixed set, chosen by the uuid's hash: two players may share one, which only serialises them. */
    private val locks = Array(LOCK_STRIPES) { Mutex() }

    /** The head to show, or null when there is none. A database failure is a failure. */
    suspend fun headFor(uuid: String): Result<AppFailure, StoredHead?> {
        // The header and the drawer ask at once; without this both would call Mojang on a first view.
        return locks[Math.floorMod(uuid.hashCode(), LOCK_STRIPES)].withLock {
            when (val read = ReadHeadStep.process(uuid)) {
                is Result.Failure -> read
                is Result.Success -> {
                    val stored = read.value
                    val now = clock()
                    when {
                        stored == null -> Result.success(null)
                        stored.headSkinUrl == stored.skinUrl -> Result.success(stored.takeIf { it.png != null })
                        stored.attemptedAt != null && Duration.between(stored.attemptedAt, now) < RETRY_AFTER ->
                            Result.success(stored.takeIf { it.png != null })
                        !budget.tryAcquire(now) -> Result.success(stored.takeIf { it.png != null })
                        else -> refresh(uuid, stored, now)
                    }
                }
            }
        }
    }

    private suspend fun refresh(uuid: String, stored: StoredHead, now: Instant): Result<AppFailure, StoredHead?> {
        val png = fetchHead.process(stored.skinUrl).getOrNull()
        val write = StoreHeadStep.process(StoreHead(uuid, png, if (png != null) stored.skinUrl else null, now))
        if (write is Result.Failure) return write
        // A failed attempt keeps the image the player already had, if any.
        val shown = png ?: stored.png
        return Result.success(
            shown?.let { StoredHead(stored.skinUrl, it, if (png != null) stored.skinUrl else stored.headSkinUrl, now) }
        )
    }

    companion object {
        private const val LOCK_STRIPES = 64

        /** How long a failed attempt is remembered before the next view may try again. */
        val RETRY_AFTER: Duration = Duration.ofHours(1)
        val default = PlayerHeads()
    }
}

/** At most [limit] texture downloads per [window], across every player. */
class FetchBudget(private val limit: Int, private val window: Duration) {
    private val taken = ArrayDeque<Instant>()

    @Synchronized
    fun tryAcquire(now: Instant): Boolean {
        while (taken.isNotEmpty() && Duration.between(taken.first(), now) >= window) taken.removeFirst()
        if (taken.size >= limit) return false
        taken.addLast(now)
        return true
    }

    companion object {
        /** A fresh deploy or a new player is one download; this is a ceiling against a loop, not a quota. */
        val default = FetchBudget(limit = 60, window = Duration.ofMinutes(2))
    }
}

data class StoreHead(val uuid: String, val png: ByteArray?, val headSkinUrl: String?, val at: Instant)

internal val ReadHeadStep = DatabaseSteps.query<String, StoredHead?>(
    SafeSQL.select("SELECT skin_url, png, head_skin_url, attempted_at FROM player_heads WHERE uuid = ?"),
    parameterSetter = { statement, uuid -> statement.setString(1, uuid) },
    resultMapper = { rs ->
        if (rs.next()) {
            StoredHead(
                skinUrl = rs.getString("skin_url"),
                png = rs.getBytes("png"),
                headSkinUrl = rs.getString("head_skin_url"),
                attemptedAt = rs.getTimestamp("attempted_at")?.toInstant(),
            )
        } else null
    },
)

/** A success (non-null [StoreHead.png]) records which skin it was made from; a failure only that it was tried. */
internal val StoreHeadStep = DatabaseSteps.update<StoreHead>(
    SafeSQL.update(
        """
        UPDATE player_heads
        SET png = COALESCE(?, png), head_skin_url = COALESCE(?, head_skin_url), attempted_at = ?
        WHERE uuid = ?
        """.trimIndent()
    ),
    parameterSetter = { statement, head ->
        statement.setBytes(1, head.png)
        statement.setString(2, head.headSkinUrl)
        statement.setTimestamp(3, java.sql.Timestamp.from(head.at))
        statement.setString(4, head.uuid)
    },
)

/**
 * Sign-in's half (MCO-722): remember the active skin's URL from the profile the player's own token
 * just fetched. With no skin there is no head, so the row goes. A change of URL clears the failed
 * attempt, so a new skin is fetched at the next view rather than after the retry wait.
 *
 * Never fails a sign-in: the caller ignores the result, and a failure is logged by type only.
 */
object RecordSkinUrlStep : Step<MinecraftProfile, AppFailure.DatabaseError, Unit> {
    private val logger = LoggerFactory.getLogger(RecordSkinUrlStep::class.java)

    private val upsert = DatabaseSteps.update<MinecraftProfile>(
        SafeSQL.insert(
            """
            INSERT INTO player_heads (uuid, skin_url) VALUES (?, ?)
            ON CONFLICT (uuid) DO UPDATE
            SET skin_url = EXCLUDED.skin_url,
                attempted_at = CASE WHEN player_heads.skin_url = EXCLUDED.skin_url THEN player_heads.attempted_at END
            """.trimIndent()
        ),
        parameterSetter = { statement, profile ->
            statement.setString(1, profile.uuid)
            statement.setString(2, profile.skinUrl)
        },
    )

    private val remove = DatabaseSteps.update<MinecraftProfile>(
        SafeSQL.delete("DELETE FROM player_heads WHERE uuid = ?"),
        parameterSetter = { statement, profile -> statement.setString(1, profile.uuid) },
    )

    override suspend fun process(input: MinecraftProfile): Result<AppFailure.DatabaseError, Unit> {
        val result = if (input.skinUrl.isNullOrBlank()) remove.process(input) else upsert.process(input)
        if (result is Result.Failure) {
            logger.warn("Could not record the skin URL for {}: {}", input.uuid, result.error::class.simpleName)
        }
        return result.map { }
    }
}

/**
 * Skin URL, then [SkinHeadRenderer]. One call on [OutboundHttp.textures], which follows no redirect,
 * has timeouts, and bounds the body at [SkinHeadRenderer.MAX_SKIN_BYTES]. A test points it at WireMock
 * through `AppConfig.mojangTexturesBaseUrl`.
 *
 * The URL is stored data that came out of a profile response, so it is held to Mojang's texture host
 * and path shape before anything is fetched (an SSRF guard), and the request goes to the configured
 * texture base plus that path, never to a host the data named. Only the UUID is ever logged, and
 * only by the caller.
 */
internal object FetchSkinHeadStep : Step<String, AppFailure, ByteArray> {
    private val logger = LoggerFactory.getLogger(FetchSkinHeadStep::class.java)
    private val texturePath = Regex("/texture/[0-9a-f]{1,128}")
    private const val TEXTURE_HOST = "textures.minecraft.net"

    override suspend fun process(input: String): Result<AppFailure, ByteArray> {
        val path = texturePathOf(input) ?: run {
            logger.warn("Refused a skin URL that is not on the texture host")
            return Result.failure(AppFailure.ApiError.UnknownError)
        }
        val skin = download(MojangTexturesApiConfig.getTextureUrl(path))
            ?: return Result.failure(AppFailure.ApiError.UnknownError)

        val head = SkinHeadRenderer.render(skin) ?: return Result.failure(AppFailure.ApiError.UnknownError)
        return Result.success(head)
    }

    /**
     * The body of a 2xx answer, or null. A redirect is a failure (the client does not follow one),
     * and a body over [SkinHeadRenderer.MAX_SKIN_BYTES] is refused from its Content-Length when it
     * names one, and otherwise by reading at most one byte past the limit.
     */
    private suspend fun download(url: String): ByteArray? = try {
        OutboundHttp.textures.prepareGet(url) {
            header(HttpHeaders.UserAgent, OutboundHttp.USER_AGENT)
            accept(ContentType.Image.PNG)
        }.execute { response ->
            val declared = response.contentLength()
            when {
                !response.status.isSuccess() -> null
                declared != null && declared > SkinHeadRenderer.MAX_SKIN_BYTES -> null
                else -> response.bodyAsChannel().readRemaining(SkinHeadRenderer.MAX_SKIN_BYTES + 1L).readByteArray()
                    .takeIf { it.size <= SkinHeadRenderer.MAX_SKIN_BYTES }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a driver or client message can name the URL.
        logger.warn("Skin download failed: {}", e::class.simpleName)
        null
    }

    /** The `/texture/<hash>` path of [url], or null unless it is on `textures.minecraft.net` (http or https). */
    internal fun texturePathOf(url: String): String? = try {
        val uri = URI(url)
        val schemeOk = uri.scheme == "http" || uri.scheme == "https"
        if (!schemeOk || uri.userInfo != null || uri.port != -1 || uri.host?.lowercase() != TEXTURE_HOST ||
            !texturePath.matches(uri.rawPath ?: "")
        ) null else uri.rawPath
    } catch (_: Exception) {
        null
    }
}
