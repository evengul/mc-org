package app.mcorg.presentation.plugins

import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.domain.Production
import app.mcorg.item.ItemGlyphSprites
import app.mcorg.presentation.templated.dsl.StylesheetBundle
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.http.content.staticResources
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Production holds a content-hashed asset for a year, and re-asks for any other version.
 *
 * The item glyph sprite (MCO-655) is only cheaper than inlining the drawings because of the first
 * half: every page draws its glyphs from it, so a sprite fetched on every page view would cost the
 * request the inlining saved. Same harness as [SecurityHeadersIT].
 */
class AssetCachingIT {

    @AfterEach
    fun restoreEnv() {
        // Production is set below; surefire reuses the JVM (MCO-379).
        AppConfig.env = Local
    }

    private fun cacheControlOf(path: String): String? {
        var header: String? = null
        testApplication {
            AppConfig.env = Production
            application { configureHTTP() }
            routing {
                assetBundles()
                staticResources("/static", "static")
            }
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status, path)
            header = response.headers[HttpHeaders.CacheControl]
        }
        return header
    }

    @Test
    fun `the current glyph sprite is held for a year`() {
        val header = cacheControlOf(ItemGlyphSprites.sprite.href)
        assertTrue(header != null && "max-age=31536000" in header && "public" in header, "was: $header")
    }

    @Test
    fun `a sprite URL naming another version is served but re-asked for`() {
        val header = cacheControlOf("/static/seam.000000000000.svg")
        assertTrue(header != null && "no-cache" in header, "was: $header")
    }

    @Test
    fun `any other SVG under static keeps the day static images get`() {
        val header = cacheControlOf("/static/icons/items/axe.svg")
        assertTrue(header != null && "max-age=86400" in header, "was: $header")
    }

    @Test
    fun `the stylesheet bundle keeps its own year`() {
        val header = cacheControlOf(StylesheetBundle.href())
        assertTrue(header != null && "max-age=31536000" in header, "was: $header")
    }
}
