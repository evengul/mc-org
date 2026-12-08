package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.domain.Test as TestEnv
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MCO-430 — a gate's refusal carries the security headers.
 *
 * The gates and the headers share `ApplicationCallPipeline.Plugins`, and a refusal calls
 * `finish()`, so a gate installed ahead of the headers sent its 401/403/503 with none of them.
 * These go through [configureFrontDoor], the function `module()` calls, so the test fails if
 * the production order regresses rather than checking an order rebuilt here.
 */
class FrontDoorTest {

    private var savedSecret: String? = null

    @BeforeEach
    fun save() {
        savedSecret = AppConfig.edgeOriginSecret
        AppConfig.edgeOriginSecret = null
    }

    @AfterEach
    fun restore() {
        AppConfig.edgeOriginSecret = savedSecret
        AppConfig.env = Local
        AppConfig.previewPassword = null
    }

    private fun refusal(expected: HttpStatusCode, setup: () -> Unit) = testApplication {
        setup()
        application { configureFrontDoor() }
        routing { get("/x") { call.respondText("ok") } }

        val response = client.get("/x")

        assertEquals(expected, response.status)
        assertSecurityHeaders(response)
    }

    private fun assertSecurityHeaders(response: HttpResponse) {
        val csp = response.headers["Content-Security-Policy"]
        assertTrue(csp != null && "frame-ancestors 'none'" in csp, "a CSP should be sent; was: $csp")
        assertEquals("nosniff", response.headers["X-Content-Type-Options"])
        assertEquals("DENY", response.headers["X-Frame-Options"])
        assertEquals(PERMISSIONS_POLICY, response.headers["Permissions-Policy"])
    }

    @Test
    fun `the preview gate's 401 carries the security headers`() = refusal(HttpStatusCode.Unauthorized) {
        AppConfig.env = TestEnv
        AppConfig.previewPassword = "s3cret"
    }

    @Test
    fun `the preview gate's misconfiguration 503 carries the security headers`() =
        refusal(HttpStatusCode.ServiceUnavailable) {
            AppConfig.env = TestEnv
            AppConfig.previewPassword = null
        }

    @Test
    fun `the edge gate's 403 carries the security headers`() = refusal(HttpStatusCode.Forbidden) {
        AppConfig.edgeOriginSecret = "edge-secret"
    }

    @Test
    fun `the edge gate refuses before the preview gate asks for a password`() = refusal(HttpStatusCode.Forbidden) {
        AppConfig.edgeOriginSecret = "edge-secret"
        AppConfig.env = TestEnv
        AppConfig.previewPassword = "s3cret"
    }
}
