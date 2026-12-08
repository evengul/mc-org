package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.domain.Production
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-356 — the security response headers.
 *
 * `configureHTTP` installed only caching and conditional headers: no CSP, no HSTS, no nosniff, and
 * framing denied on exactly one route.
 */
class SecurityHeadersIT {

    @AfterEach
    fun restoreEnv() {
        // One test below sets Production; surefire reuses the JVM (MCO-379).
        AppConfig.env = Local
    }

    private fun headersOf(env: app.mcorg.domain.Env, assertions: (Map<String, String?>) -> Unit) = testApplication {
        AppConfig.env = env
        application { configureHTTP() }
        routing { get("/anything") { call.respondText("ok") } }

        val response = createClient { followRedirects = false }.get("/anything")
        assertEquals(HttpStatusCode.OK, response.status)

        assertions(
            listOf(
                "Content-Security-Policy",
                "X-Content-Type-Options",
                "X-Frame-Options",
                "Referrer-Policy",
                "Permissions-Policy",
                "Strict-Transport-Security",
            ).associateWith { response.headers[it] }
        )
    }

    @Test
    fun `every response carries the baseline headers`() {
        headersOf(Local) { headers ->
            assertEquals("nosniff", headers["X-Content-Type-Options"])
            assertEquals("DENY", headers["X-Frame-Options"])
            assertEquals("strict-origin-when-cross-origin", headers["Referrer-Policy"])
            assertEquals(PERMISSIONS_POLICY, headers["Permissions-Policy"])
            assertTrue(headers["Content-Security-Policy"] != null, "a CSP should be sent")
        }
    }

    @Test
    fun `the sign-in pass-through page sends no Referer, and only it (MCO-772)`() = testApplication {
        // Its URL carries Microsoft's authorization code, and it loads same-origin assets and
        // forwards to the chain, each of which would be sent that URL under the default policy.
        AppConfig.env = Local
        application { configureHTTP() }
        routing {
            get("/auth/oidc/microsoft-redirect") { call.respondText("ok") }
            get("/auth/oidc/microsoft-complete") { call.respondText("ok") }
        }
        val client = createClient { followRedirects = false }

        assertEquals(listOf("no-referrer"), client.get("/auth/oidc/microsoft-redirect?code=c").headers.getAll("Referrer-Policy"))
        assertEquals("strict-origin-when-cross-origin", client.get("/auth/oidc/microsoft-complete").headers["Referrer-Policy"])
    }

    @Test
    fun `the CSP still allows the SRI-pinned jsDelivr htmx script`() {
        // Layout.kt loads htmx from jsDelivr with an integrity hash. A CSP that forgot it would
        // break every interactive page in the app.
        headersOf(Local) { headers ->
            val csp = headers["Content-Security-Policy"]!!
            assertTrue(
                "https://cdn.jsdelivr.net" in csp,
                "the CSP must allow the pinned HTMX scripts; was: $csp",
            )
        }
    }

    @Test
    fun `script-src allows neither inline script nor eval (MCO-415)`() {
        // No template carries inline JavaScript (ScriptBundleTest) and none writes a string for
        // htmx to evaluate (htmx-no-eval.js). A behaviour is a data- hook and a listener in the
        // bundle, never a reason to put a keyword back. Compared whole, so a new source shows up
        // too; style-src keeps 'unsafe-inline', so the keyword is checked per directive.
        headersOf(Local) { headers ->
            val csp = headers["Content-Security-Policy"]!!
            val scriptSrc = csp.split(";").map { it.trim() }.single { it.startsWith("script-src ") }
            assertEquals("script-src 'self' https://cdn.jsdelivr.net", scriptSrc, "was: $csp")
            assertFalse("'unsafe-eval'" in csp, "nothing evaluates strings; was: $csp")
        }
    }

    @Test
    fun `the CSP denies framing, off-site forms and plugins`() {
        headersOf(Local) { headers ->
            val csp = headers["Content-Security-Policy"]!!
            assertTrue("frame-ancestors 'none'" in csp, "was: $csp")
            assertTrue("form-action 'self'" in csp, "was: $csp")
            assertTrue("object-src 'none'" in csp, "was: $csp")
            assertTrue("base-uri 'self'" in csp, "was: $csp")
        }
    }

    @Test
    fun `Permissions-Policy switches off the powerful features (MCO-430)`() {
        headersOf(Local) { headers ->
            val policy = headers["Permissions-Policy"]!!
            listOf("camera=()", "microphone=()", "geolocation=()", "payment=()", "usb=()").forEach {
                assertTrue(it in policy, "expected $it; was: $policy")
            }
        }
    }

    @Test
    fun `HSTS is sent in production only, and without preload`() {
        // Sending it from a local http listener pins the browser to HTTPS for a host that does
        // not serve it, and the remedy is clearing site data rather than a code change.
        headersOf(Local) { headers ->
            assertNull(headers["Strict-Transport-Security"], "HSTS must not be sent locally")
        }
        headersOf(Production) { headers ->
            val hsts = headers["Strict-Transport-Security"]
            assertTrue(hsts != null && "max-age=31536000" in hsts, "was: $hsts")
            // preload is close to irreversible; adding it is a decision, not a tidy-up (MCO-430).
            assertTrue("preload" !in hsts!!, "was: $hsts")
        }
    }

    @Test
    fun `the CSP lets images load from the file bucket and nowhere else off-site (MCO-645)`() {
        val csp = contentSecurityPolicy("https://acct.r2.cloudflarestorage.com/")
        val imgSrc = csp.split("; ").single { it.startsWith("img-src") }
        assertEquals("img-src 'self' data: https://acct.r2.cloudflarestorage.com", imgSrc)
        assertEquals("http://localhost:3900", storageOrigin("http://localhost:3900"))
        assertEquals("", storageOrigin("not a url"))
        assertTrue(contentSecurityPolicy("").contains("img-src 'self' data:;"))
    }
}
