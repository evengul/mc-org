package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Production
import app.mcorg.presentation.templated.dsl.AssetBundle
import app.mcorg.presentation.templated.dsl.ScriptBundle
import app.mcorg.presentation.templated.dsl.StylesheetBundle
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.plugins.cachingheaders.*
import io.ktor.server.plugins.conditionalheaders.*
import io.ktor.server.request.path

/**
 * Content Security Policy (MCO-356).
 *
 * **Read the `'unsafe-inline'` and `'unsafe-eval'` before assuming this stops XSS.** The app emits
 * inline `<script>` blocks (`Alert.kt`), 35 inline `on*` handlers, and htmx attributes that are
 * eval'd — so a policy without both would break the UI on the first page load. What this policy
 * therefore buys is control of *origins*: an injected `<script src>` cannot pull from an
 * attacker's host, `base-uri` cannot be repointed, forms cannot post off-site, and nothing can be
 * framed. It does **not** contain the two latent injection sinks MCO-356 names.
 *
 * Getting there means moving the inline JavaScript into files, and running htmx's own evaluation
 * through its `hx-csp` extension (`safeEval`) — tracked as its own issue, with dropping these two
 * keywords as the acceptance criterion. Until then this is origin control, and should be
 * described as such.
 *
 * `cdn.jsdelivr.net` is here for the SRI-pinned htmx script in `Layout.kt`. Everything else
 * is served from this origin, including fonts and icons — icons are inline SVG, not fetched.
 *
 * **No `report-uri` / `report-to`, deliberately (MCO-430).** A report endpoint is a route that
 * anyone can post to without signing in, so it would need its own `rateLimited` block and storage
 * for what it collects — a new unauthenticated write path to catch violations at a scale where
 * there are almost none. A directive that turns out too tight is found in the browser console
 * instead: MCO-415 ships its tightened policy as `Content-Security-Policy-Report-Only` first and
 * reads the console before enforcing it.
 */
internal fun contentSecurityPolicy(fileStorageEndpoint: String): String = listOf(
    "default-src 'self'",
    // 'unsafe-eval' is here for htmx, not for us. Its `hx-on:` handlers and `hx-vals="js:..."`
    // expressions are compiled with the Function constructor, so a policy without it does not
    // merely weaken the page — it silently breaks every modal, inline-edit and search-as-you-type
    // in the app. htmx 4 removed `allowEval`; its `hx-csp` extension is the way out, replacing
    // the Function constructor with nonce-bearing script elements.
    "script-src 'self' https://cdn.jsdelivr.net 'unsafe-inline' 'unsafe-eval'",
    "style-src 'self' 'unsafe-inline'",
    // Uploaded images are read by the browser straight from the bucket, through signed URLs the
    // page renders (MCO-776, MCO-645): the bucket's origin, and only that, is an image source.
    "img-src 'self' data: ${storageOrigin(fileStorageEndpoint)}".trimEnd(),
    "font-src 'self'",
    "connect-src 'self'",
    // The modern spelling of X-Frame-Options; both are sent, since neither covers every browser
    // a hobby product's users might bring.
    "frame-ancestors 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "object-src 'none'",
).joinToString("; ")

/**
 * `scheme://host[:port]` of the bucket endpoint, the part a CSP source names; empty when the
 * endpoint is not a URL, which leaves images to this origin alone.
 */
internal fun storageOrigin(endpoint: String): String = try {
    val url = java.net.URI(endpoint.trim())
    if (url.scheme in setOf("http", "https") && !url.host.isNullOrBlank()) {
        "${url.scheme}://${url.host}" + (if (url.port != -1) ":${url.port}" else "")
    } else ""
} catch (_: Exception) {
    ""
}

/** Built once, after startup has read the configuration (main() reads it before any route). */
private val CONTENT_SECURITY_POLICY: String by lazy { contentSecurityPolicy(AppConfig.fileStorage.endpoint) }

/**
 * A year, with subdomains, and **not** preload-eligible: the list requires the `preload` token, and
 * it is left out on purpose. Without it the header is undone by sending a shorter max-age; with it,
 * browsers ship the domain hard-coded as HTTPS-only, and removal takes months of browser releases.
 * Adding it is the owner's call, not a tidy-up.
 *
 * Production only: sending HSTS from a local `http://localhost` run would pin the browser to HTTPS
 * for a host that does not serve it, and the fix for that is clearing site data rather than
 * editing code.
 */
private const val STRICT_TRANSPORT_SECURITY = "max-age=31536000; includeSubDomains"

/**
 * Browser features no page of Seam uses, switched off for this origin and anything it might frame
 * (MCO-430). The app calls no `navigator.*` API, embeds no iframe, and its one third-party script
 * (htmx, from jsDelivr) asks for none of these — so the policy costs nothing and means an injected
 * script cannot prompt for the camera, the microphone or a location in Seam's name.
 *
 * Only feature names Chrome recognises: an unknown one logs "Unrecognized feature" on every page,
 * noise in the console MCO-415 reads for CSP violations. Clipboard and fullscreen are left alone:
 * neither reaches a device, a sensor or a location, which is what the list above is for.
 */
internal const val PERMISSIONS_POLICY =
    "accelerometer=(), camera=(), geolocation=(), gyroscope=(), magnetometer=(), microphone=(), " +
        "midi=(), payment=(), usb=()"

/**
 * Response headers applied to everything (MCO-356).
 *
 * `configureHTTP` previously installed only caching and conditional headers — no CSP, no HSTS, no
 * nosniff, and framing denied on exactly one route. `force_https` in fly.toml covers transport,
 * but nothing covered the browser-side behaviours.
 */
private fun Application.installSecurityHeaders() {
    intercept(ApplicationCallPipeline.Plugins) {
        val headers = call.response.headers
        headers.append("Content-Security-Policy", CONTENT_SECURITY_POLICY, safeOnly = false)
        headers.append("X-Content-Type-Options", "nosniff", safeOnly = false)
        headers.append("X-Frame-Options", "DENY", safeOnly = false)
        // Send the path to same-origin navigations, only the origin cross-site. Query strings on
        // this app can carry redirect targets and user codes (documentation/logging.md).
        headers.append("Referrer-Policy", "strict-origin-when-cross-origin", safeOnly = false)
        headers.append("Permissions-Policy", PERMISSIONS_POLICY, safeOnly = false)
        if (AppConfig.env == Production) {
            headers.append(HttpHeaders.StrictTransportSecurity, STRICT_TRANSPORT_SECURITY, safeOnly = false)
        }
    }
}

fun Application.configureHTTP() {
    installSecurityHeaders()

    if (AppConfig.env == Production) {
        install(CachingHeaders) {
            options { call, outgoingContent ->
                when (outgoingContent.contentType?.withoutParameters()) {
                    ContentType.Text.CSS -> bundleCaching(StylesheetBundle, call.request.path(), unbundledMaxAge = ONE_DAY)
                    ContentType.Text.JavaScript -> bundleCaching(ScriptBundle, call.request.path(), unbundledMaxAge = 15 * 60)
                    ContentType.Text.Xml -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = 24 * 60 * 60))
                    ContentType.Font.Any -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = 24 * 60 * 60))
                    else -> null
                }
            }
        }
    } else {
        install(CachingHeaders) {
            options { _, outgoingContent ->
                when (outgoingContent.contentType?.withoutParameters()) {
                    ContentType.Text.Xml -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = 24 * 60 * 60))
                    ContentType.Font.Any -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = 24 * 60 * 60))
                    else -> null
                }
            }
        }
    }
    install(ConditionalHeaders)
}

private const val ONE_DAY = 24 * 60 * 60
private const val ONE_YEAR = 365 * ONE_DAY

/**
 * A bundle is content-addressed, so the URL that names the current version can be held for a
 * year: a deploy changes the hash and with it the URL. Any other version — a stale hash, or
 * `styleguide.html`'s `seam.latest.css` — is served but must be re-asked for. A file fetched one
 * by one keeps the max-age it always had; only the styleguide links those now.
 */
private fun bundleCaching(bundle: AssetBundle, path: String, unbundledMaxAge: Int): CachingOptions =
    when (bundle.versionOf(path)) {
        null -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = unbundledMaxAge))
        bundle.current().version ->
            CachingOptions(CacheControl.MaxAge(maxAgeSeconds = ONE_YEAR, visibility = CacheControl.Visibility.Public))
        else -> CachingOptions(CacheControl.NoCache(null))
    }
