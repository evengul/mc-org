package app.mcorg.config

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import io.ktor.http.*

sealed class ApiConfig(
    internal val baseUrl: String
) {
    abstract fun getContentType(): ContentType
    open fun acceptContentType(): ContentType = ContentType.Application.Json
    /** Sent on every request. Overridden by [TestApiConfig] so a WireMock test can tell the two apart. */
    open fun getUserAgent(): String = OutboundHttp.USER_AGENT

    enum class ProviderType {
        DEFAULT,
        FAKE
    }

    /**
     * Whether a 429 from this host closes [DefaultApiProvider]'s gate for *every* caller until its
     * `Retry-After` (MCO-425). Right for a host that throttles Seam as one client — piston-meta,
     * which only the ingest calls. Wrong for the sign-in hosts: Microsoft and Xbox throttle per
     * account or token as often as per IP, and a gate keyed by host would turn one player's 429
     * into every player's failed sign-in. Those get the 429 back as an `HttpError`, unretried.
     */
    open val gatesOnTooManyRequests: Boolean get() = false

    var provider: ProviderType = ProviderType.DEFAULT
    var fakeResponses : ((httpMethod: HttpMethod, url: String) -> Result<AppFailure.ApiError, String>)? = null

    fun useFakeProvider(responses: (httpMethod: HttpMethod, url: String) -> Result<AppFailure.ApiError, String>) {
        fakeResponses = responses
        provider = ProviderType.FAKE
    }

    fun resetProvider() {
        fakeResponses = null
        provider = ProviderType.DEFAULT
    }

    fun getProvider(): ApiProvider {
        return when(provider) {
            ProviderType.DEFAULT -> DefaultApiProvider(this)
            ProviderType.FAKE -> FakeApiProvider(this, fakeResponses ?: throw IllegalStateException("Fake responses must be provided for FAKE provider"))
        }
    }
}

object MicrosoftLoginApiConfig : ApiConfig(AppConfig.microsoftLoginBaseUrl) {
    override fun getContentType() = ContentType.Application.Json

    fun getTokenUrl() = "${AppConfig.microsoftLoginBaseUrl}/consumers/oauth2/v2.0/token"
}

object XboxAuthApiConfig : ApiConfig(AppConfig.xboxAuthBaseUrl) {
    override fun getContentType() = ContentType.Application.Json

    fun getAuthenticateUrl() = "${AppConfig.xboxAuthBaseUrl}/user/authenticate"
}

object XstsAuthorizationApiConfig : ApiConfig(AppConfig.xstsAuthBaseUrl) {
    override fun getContentType() = ContentType.Application.Json

    fun getAuthorizeUrl() = "${AppConfig.xstsAuthBaseUrl}/xsts/authorize"
}

object MinecraftApiConfig : ApiConfig(AppConfig.minecraftBaseUrl) {
    override fun getContentType() = ContentType.Application.Json

    fun getAuthenticateUrl() = "${AppConfig.minecraftBaseUrl}/authentication/login_with_xbox"
    fun getProfileUrl() = "${AppConfig.minecraftBaseUrl}/minecraft/profile"
}

object MojangLauncherMetaApiConfig : ApiConfig(AppConfig.launcherMetaBaseUrl) {
    override fun getContentType() = ContentType.Application.Json
    override val gatesOnTooManyRequests get() = true

    fun getVersionManifestUrl() = "${baseUrl}/mc/game/version_manifest_v2.json"
}

/** The skin PNG itself, from Mojang's texture host, at a URL the player's own profile named (MCO-722). */
object MojangTexturesApiConfig : ApiConfig("https://textures.minecraft.net") {
    override fun getContentType() = ContentType.Application.Json
    override fun acceptContentType() = ContentType.Image.PNG

    fun getTextureUrl(path: String) = "${AppConfig.mojangTexturesBaseUrl}$path"
}

/**
 * RedenMC's undocumented public JSON API (MCO-845): search, and one design's details. Its owner
 * said on 2026-12-12 that Seam may use it, and asked for no rate limit or User-Agent; the adapter
 * keeps its own budget anyway ([app.mcorg.pipeline.idea.source.RedenMc]).
 */
object RedenMcApiConfig : ApiConfig("https://api.redenmc.com") {
    override fun getContentType() = ContentType.Application.Json

    fun searchUrl(query: String, pageSize: Int) =
        "${AppConfig.redenMcApiBaseUrl}/api/mc-services/litematica/search?q=${query.encodeURLParameter()}&lang=en&page=1&pageSize=$pageSize"

    /** [key] has been held to the adapter's key shape before it gets here: it is a path segment. */
    fun designUrl(key: String) = "${AppConfig.redenMcApiBaseUrl}/api/mc-services/yisibite/$key/info/en"
}

/**
 * RedenMC's image host (MCO-845). It answers only to a Referer on its whitelist, which holds
 * `https://app.seam.gg/`; an image is copied from it once, never shown from it.
 */
object RedenMcStaticApiConfig : ApiConfig("https://static.redenmc.com") {
    override fun getContentType() = ContentType.Application.Json
    override fun acceptContentType() = ContentType.Image.Any

    /** [path] has been held to `/hashed/<hash>.<ext>` before it gets here. */
    fun imageUrl(path: String) = "${AppConfig.redenMcStaticBaseUrl}$path"
}

/**
 * @param baseUrl defaulted so existing `TestApiConfig()` call sites are unchanged. Overridable so
 * a test can point the real [DefaultApiProvider] at a WireMock port and exercise the shared
 * client's own behaviour — retry, timeouts, rate limiting — rather than a fake (MCO-354).
 * [ApiConfig] is sealed, so a test source set cannot subclass it and needs this seam.
 */
class TestApiConfig(
    baseUrl: String = "https://api.example.com",
    override val gatesOnTooManyRequests: Boolean = false,
) : ApiConfig(baseUrl) {
    override fun getContentType(): ContentType = ContentType.Application.Json
    override fun acceptContentType(): ContentType = ContentType.Application.Json
    override fun getUserAgent(): String = "Seam-Test/1.0"
}
