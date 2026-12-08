package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Env
import app.mcorg.domain.Local
import app.mcorg.domain.Production
import io.ktor.client.request.get
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.http.content.staticResources
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * MCO-652 — fonts and images under `/static` are sent with a day's `Cache-Control`.
 *
 * The font rule compared `ContentType.Font.Any` to `font/woff2` by equality and never matched, so fonts went out
 * with no `Cache-Control` while the code read as covered. These requests go through the real
 * `staticResources` route, so the content type is whatever Ktor actually picks for the file.
 */
class StaticAssetCachingTest {

    @AfterEach
    fun restoreEnv() {
        AppConfig.env = Local
    }

    private fun cacheControlOf(env: Env, path: String): String? {
        var header: String? = null
        testApplication {
            AppConfig.env = env
            application { configureHTTP() }
            routing {
                staticResources("/static", "static")
                get("/image-route") { call.respondBytes(byteArrayOf(1), ContentType.Image.PNG) }
            }
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status, path)
            header = response.headers.getAll(HttpHeaders.CacheControl)?.joinToString(" | ")
        }
        return header
    }

    @ParameterizedTest
    @MethodSource("environments")
    fun `a font is kept for a day`(env: Env) {
        assertEquals("max-age=86400", cacheControlOf(env, "/static/fonts/inter-500.woff2"))
    }

    @ParameterizedTest
    @MethodSource("environments")
    fun `an svg is kept for a day`(env: Env) {
        assertEquals("max-age=86400", cacheControlOf(env, "/static/seam-mark.svg"))
    }

    @ParameterizedTest
    @MethodSource("environments")
    fun `a png is kept for a day`(env: Env) {
        assertEquals("max-age=86400", cacheControlOf(env, "/static/favicon-32.png"))
    }

    @ParameterizedTest
    @MethodSource("environments")
    fun `an image from a route outside static keeps its own caching`(env: Env) {
        // The player head sets `private` itself; the static rule must not append a second header.
        assertNull(cacheControlOf(env, "/image-route"))
    }

    companion object {
        @JvmStatic
        fun environments() = listOf(Local, Production)
    }
}
