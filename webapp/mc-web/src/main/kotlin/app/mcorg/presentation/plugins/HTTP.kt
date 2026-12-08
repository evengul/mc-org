package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Production
import app.mcorg.pipeline.auth.MICROSOFT_REDIRECT_PATH
import app.mcorg.presentation.templated.dsl.AssetBundle
import app.mcorg.item.ItemGlyphSprites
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
 * **This policy contains injected script, not only where it loads from (MCO-415).** `script-src`
 * carries neither `'unsafe-inline'` nor `'unsafe-eval'`, so markup that reaches a page through an
 * injection sink (the two MCO-356 names, or a future one) cannot run: no inline `<script>` body, no
 * `on*` attribute, no `javascript:` URL, no string handed to `eval` or the Function constructor.
 * On top of that it controls *origins*: an injected `<script src>` cannot pull from an attacker's
 * host, `base-uri` cannot be repointed, forms cannot post off-site, and nothing can be framed.
 *
 * It holds only while every behaviour lives in the script bundle. `ScriptBundleTest` fails the
 * build on inline JavaScript in any template (MCO-789, MCO-549), and `htmx-no-eval.js` refuses
 * any string htmx is asked to evaluate (MCO-790). A behaviour is a `data-` hook and a listener in
 * the bundle, never a reason to put a keyword back.
 *
 * **Cloudflare can inject script into production pages**, and only there: a `fly.dev` preview is
 * not behind the `seam.gg` zone. Email Address Obfuscation's decoder is a same-origin `<script src>`
 * under `/cdn-cgi/`, which `'self'` allows. JavaScript Detections (the
 * `/cdn-cgi/challenge-platform/scripts/jsd/` loader) injects an inline script carrying the
 * request's ray id, which no hash can allow. The policy blocks it, and every production page logs
 * one CSP violation for it. That is accepted: on the Free plan it cannot be switched off in the
 * dashboard, and its bot signal feeds nothing Seam uses. Cloudflare copies a nonce from this header
 * onto what it injects, so a per-request nonce would let it run if it ever matters; `Cache-Control:
 * no-transform` on HTML would stop the injection instead. Rocket Loader would rewrite every script
 * tag. Before turning a zone feature on, check whether it injects script.
 *
 * `style-src` keeps `'unsafe-inline'`. Inline styles are a far weaker vector, and the "no inline
 * `style =`" rule keeps them rare.
 *
 * `cdn.jsdelivr.net` is here for the SRI-pinned htmx script in `Layout.kt`. Everything else
 * is served from this origin, including fonts and icons — icons are inline SVG, not fetched.
 *
 * **No `report-uri` / `report-to`, deliberately (MCO-430).** A report endpoint is a route that
 * anyone can post to without signing in, so it would need its own `rateLimited` block and storage
 * for what it collects — a new unauthenticated write path to catch violations at a scale where
 * there are almost none. A directive that turns out too tight is found in the browser console
 * instead.
 *
 * That is also why the tightened policy shipped enforced, with no `Content-Security-Policy-Report-Only`
 * step first: without a report endpoint, report-only shows violations only in the console of
 * whoever is browsing, which a `preview` deploy with the policy enforced shows just as well, at no
 * risk. The one thing a preview cannot show, Cloudflare's injections, is checked on the zone
 * directly, and a revert is one deploy.
 */
internal fun contentSecurityPolicy(fileStorageEndpoint: String): String = listOf(
    "default-src 'self'",
    // No 'unsafe-eval' (MCO-549). htmx compiles `hx-on:` handlers and `js:` hx-vals with the
    // Function constructor; there are none left, and `scripts/htmx-no-eval.js` refuses any that come
    // back (MCO-790) under every policy. The way out was removing the strings, not htmx's `hx-csp`
    // extension, which would keep them and add a per-request nonce.
    // No 'unsafe-inline' (MCO-415): every handler and script body moved into the bundle.
    "script-src 'self' https://cdn.jsdelivr.net",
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
 * Send the path to same-origin navigations, only the origin cross-site. Query strings on this app
 * can carry redirect targets and user codes (documentation/logging.md).
 *
 * Nothing at all from the sign-in pass-through page (MCO-772): its URL holds Microsoft's
 * authorization code, and the page loads the stylesheet, the scripts and the chain it forwards to,
 * all same-origin, each of which would otherwise be sent the whole URL. The chain's own 302 does not
 * need the same: the forward leaves with no referrer at all, and a redirect's policy cannot bring one
 * back. Measured in Chromium, on the wire and as `document.referrer` where the sign-in lands.
 *
 * Chosen here by path because these headers are appended before the route runs, and a second
 * header from the route would leave the browser to pick between them.
 */
internal fun referrerPolicy(path: String): String =
    if (path == MICROSOFT_REDIRECT_PATH) "no-referrer" else "strict-origin-when-cross-origin"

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
        headers.append("Referrer-Policy", referrerPolicy(call.request.path()), safeOnly = false)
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
                    ContentType.Image.SVG -> glyphSpriteCaching(call.request.path())
                        ?: staticFileCaching(call.request.path(), outgoingContent.contentType)
                    else -> staticFileCaching(call.request.path(), outgoingContent.contentType)
                }
            }
        }
    } else {
        install(CachingHeaders) {
            options { call, outgoingContent ->
                staticFileCaching(call.request.path(), outgoingContent.contentType)
            }
        }
    }
    install(ConditionalHeaders)
}

private const val ONE_DAY = 24 * 60 * 60
private const val ONE_YEAR = 365 * ONE_DAY

/**
 * Fonts and images under `/static` are kept for a day (MCO-652). Their file names carry no hash,
 * so a year would pin a changed logo or font for that long; a day is what a deploy can wait for.
 *
 * A content type is a pattern here, not a value: `ContentType.Font.Any` *matches* `font/woff2` but is not equal
 * to it, and comparing with `when (contentType)` left fonts with no `Cache-Control` at all.
 *
 * Only `/static`: a route that answers with an image sets its own caching (the player head is
 * `private`), and a second rule here would append a second, public-looking `Cache-Control` to it.
 */
internal fun staticFileCaching(path: String, contentType: ContentType?): CachingOptions? {
    val type = contentType?.withoutParameters() ?: return null
    return when {
        type == ContentType.Text.Xml -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = ONE_DAY))
        !path.startsWith("/static/") -> null
        type.match(ContentType.Font.Any) || type.match(ContentType.Image.Any) ->
            CachingOptions(CacheControl.MaxAge(maxAgeSeconds = ONE_DAY))
        else -> null
    }
}

/**
 * A bundle is content-addressed, so the URL that names the current version can be held for a
 * year: a deploy changes the hash and with it the URL. Any other version — a stale hash, or
 * `styleguide.html`'s `seam.latest.css` — is served but must be re-asked for. A file fetched one
 * by one keeps the max-age it always had; only the styleguide links those now.
 */
private fun bundleCaching(bundle: AssetBundle, path: String, unbundledMaxAge: Int): CachingOptions =
    versionedCaching(bundle.versionOf(path), bundle.current().version)
        ?: CachingOptions(CacheControl.MaxAge(maxAgeSeconds = unbundledMaxAge))

/** The glyph sprite, by the same rule. Null for any other SVG, which then gets [staticFileCaching]'s day. */
private fun glyphSpriteCaching(path: String): CachingOptions? =
    versionedCaching(ItemGlyphSprites.versionOf(path), ItemGlyphSprites.sprite.version)

private fun versionedCaching(requested: String?, current: String): CachingOptions? =
    when (requested) {
        null -> null
        current -> CachingOptions(CacheControl.MaxAge(maxAgeSeconds = ONE_YEAR, visibility = CacheControl.Visibility.Public))
        else -> CachingOptions(CacheControl.NoCache(null))
    }
