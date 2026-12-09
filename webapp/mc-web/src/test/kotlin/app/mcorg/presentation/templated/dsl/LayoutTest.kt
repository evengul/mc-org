package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class LayoutTest {

    private fun render(block: kotlinx.html.FlowContent.() -> Unit): String {
        return createHTML().div { block() }
    }

    @Test
    fun `pageShell returns complete HTML document`() {
        val html = pageShell(pageTitle = "Test Page") {
            div { +"Hello" }
        }
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("<html"))
        assertTrue(html.contains("lang=\"en\""))
    }

    @Test
    fun `pageShell includes charset meta`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("charset=\"utf-8\"") || html.contains("charset=\"UTF-8\""))
    }

    @Test
    fun `pageShell includes viewport meta`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("viewport"))
        assertTrue(html.contains("width=device-width"))
    }

    @Test
    fun `pageShell links the web app manifest`() {
        val html = pageShell { div { } }
        val link = Regex("<link[^>]*rel=\"manifest\"[^>]*>").find(html)?.value
        assertTrue(link != null, "no manifest link: $html")
        assertTrue(link.contains("href=\"/static/manifest.webmanifest\""), link)
        assertTrue(link.contains("crossorigin=\"use-credentials\""), "the preview's Basic auth would refuse it: $link")
    }

    @Test
    fun `the web app manifest parses and every icon it names exists`() {
        val text = LayoutTest::class.java.getResource("/static/manifest.webmanifest")?.readText()
        assertTrue(text != null, "manifest not on the classpath")
        val manifest = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
        val icons = manifest.getValue("icons").jsonArray.map { it.jsonObject.getValue("src").jsonPrimitive.content }
        assertTrue(icons.isNotEmpty())
        icons.forEach { src -> assertTrue(LayoutTest::class.java.getResource(src) != null, "missing icon $src") }
    }

    @Test
    fun `pageShell puts the page first and the brand last in the title`() {
        val html = pageShell(pageTitle = "Survival roadmap") { div { } }
        assertTrue(html.contains("<title>Survival roadmap | Seam</title>"), html)
    }

    @Test
    fun `pageShell with no page title is titled Seam alone`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("<title>Seam</title>"), html)
    }

    @Test
    fun `pageShell links the one stylesheet bundle`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("href=\"${StylesheetBundle.href()}\""))
    }

    @Test
    fun `pageShell links no stylesheet individually`() {
        val html = pageShell { div { } }
        assertFalse(html.contains("/static/styles/"), "a per-page stylesheet link is back: $html")
    }

    @Test
    fun `pageShell links the one script bundle, deferred`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("src=\"${ScriptBundle.href()}\" defer"), html)
    }

    @Test
    fun `pageShell links no script individually`() {
        val html = pageShell { div { } }
        assertFalse(html.contains("/static/scripts/"), "a per-page script link is back: $html")
    }

    @Test
    fun `pageShell draws the navigation progress bar once, hidden, ahead of the page`() {
        val html = pageShell { div("page-body") { } }
        val bar = """<div class="nav-progress" data-nav-progress="" aria-hidden="true"></div>"""
        assertTrue(html.contains(bar), html)
        assertTrue(html.indexOf(bar) == html.lastIndexOf(bar), "drawn twice: $html")
        assertTrue(html.indexOf(bar) < html.indexOf("page-body"), "the bar comes after the page: $html")
        assertTrue(ScriptBundle.current().content.contains("/* ==== nav-progress.js ==== */"))
    }

    @Test
    fun `pageShell does not include Google Fonts`() {
        val html = pageShell { div { } }
        assertFalse(html.contains("fonts.googleapis.com"))
        assertFalse(html.contains("fonts.gstatic.com"))
    }

    @Test
    fun `pageShell does not include old CSS files`() {
        val html = pageShell { div { } }
        assertFalse(html.contains("/static/styles/root.css"))
        assertFalse(html.contains("/static/styles/styles.css"))
    }

    @Test
    fun `pageShell does not include theme script`() {
        val html = pageShell { div { } }
        assertFalse(html.contains("theme-switcher"))
        assertFalse(html.contains("data-theme"))
    }

    @Test
    fun `pageShell includes the confirmation modal dialog, and its script via the bundle`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("confirm-modal"))
        assertTrue(ScriptBundle.current().content.contains("/* ==== confirmation-modal.js ==== */"))
    }

    @Test
    fun `pageShell includes HTMX script`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("htmx"))
    }

    @Test
    fun `pageShell loads htmx 4 and no htmx 2 extension`() {
        val html = pageShell { div { } }
        assertTrue(html.contains("htmx.org@4."), html)
        assertFalse(html.contains("response-targets"), "htmx 4 has no response-targets; hx-status replaces it")
        assertFalse(html.contains("hx-ext="), "htmx 4 removed hx-ext; an extension registers by loading")
    }

    @Test
    fun `pageShell loads no htmx history cache, so a reporter token is never snapshotted`() {
        // htmx 4 restores history from the server. The hx-history-cache extension puts back htmx
        // 2's snapshot of document.body in sessionStorage, which once held a plaintext reporter
        // token (ReporterSection.mintedTokenReveal).
        val html = pageShell { div { } }
        assertFalse(html.contains("history-cache"), html)
        assertFalse(ScriptBundle.current().content.contains("history-cache"))
    }

    @Test
    fun `htmx leaves the indicator CSS to modal css`() {
        // htmx 4's injected rule sets visibility:hidden, which kept the schematic upload's
        // .is-uploading spinner invisible.
        assertTrue(HTMX_CONFIG.contains("\"includeIndicatorCSS\": false"), HTMX_CONFIG)
    }

    @Test
    fun `pageShell configures htmx before the htmx script reads it`() {
        val html = pageShell { div { } }
        val config = html.indexOf("name=\"htmx-config\"")
        assertTrue(config >= 0, "no htmx-config meta")
        assertTrue(config < html.indexOf("htmx.org@4."), "htmx reads its config once, when it loads")
    }

    @Test
    fun `pageShell renders body content`() {
        val html = pageShell {
            div("my-content") { +"Hello World" }
        }
        assertTrue(html.contains("my-content"))
        assertTrue(html.contains("Hello World"))
    }

    @Test
    fun `container emits div with container class`() {
        val html = render { container { +"content" } }
        assertTrue(html.contains("class=\"container\""))
        assertTrue(html.contains("content"))
    }

    @Test
    fun `surface emits div with surface class`() {
        val html = render { surface { +"panel" } }
        assertTrue(html.contains("class=\"surface\""))
        assertTrue(html.contains("panel"))
    }

    @Test
    fun `divider emits div with divider class`() {
        val html = render { divider() }
        assertTrue(html.contains("class=\"divider\""))
    }
}
