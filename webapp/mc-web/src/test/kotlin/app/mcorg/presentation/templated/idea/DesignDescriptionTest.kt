package app.mcorg.presentation.templated.idea

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** MCO-839: a design's description is a small, safe subset of Markdown. */
class DesignDescriptionTest {

    private fun render(text: String): String =
        createHTML(prettyPrint = false).div { designDescription(text) }
            .removePrefix("<div>").removeSuffix("</div>")
            .removePrefix("<div class=\"design-description\">").removeSuffix("</div>")

    private val link = "target=\"_blank\" class=\"design-description__link\" rel=\"ugc nofollow noopener\""

    // --- Line breaks and paragraphs --------------------------------------------------------------

    @Test
    fun `a single line break is a line break, a blank line a new paragraph`() {
        assertEquals(
            "<p>one<br>two</p><p>three</p>",
            render("one\ntwo\n\nthree")
        )
    }

    /** The 71k Ice Farm's description as it is stored in production, trailing space and all. */
    private val iceFarmLines = listOf(
        "Description",
        "A simple ice farm.",
        "Positives",
        "Cheap flying machines",
        "Negatives",
        "Produces ~1k ice/h less than theoretical maximum",
        "Does not contain a source of XP",
        "Requires some ice prefill",
        "Higher build effort flying machines",
        "Design Specifications",
        "Uses push-down flying machines for lower cost, at the expense of higher build effort.",
        "Uses lava sources as a delay for triggering flying machines.",
        "Instructions",
        "Notes",
        "This design is directional. Do not rotate.",
        "Lava will pool on the ground beneath the farm while running. Holes may be added to catch the lava if desired.",
        "On/off toggle is not spamproof. Do not spam.",
        "Mob switch is required while using the farm.",
        "Build",
        "Candles may be replaced with scaffolding.",
        "Must be built in a biome with a base temperature less than or equal to 0.05.",
        "How to use",
        "Stand on the white stained glass next to the hoppers.",
        "Flick the lever to toggle the farm.",
        "Look at the ice and mine at a 1gt (0.05 second) interval.",
        "After stopping the farm, wait for the comparator fader to fully unpower before unloading (this may take up to 2.5 minutes).",
    )

    @Test
    fun `the 71k Ice Farm's label lines stay on their own lines without being edited`() {
        val iceFarm = iceFarmLines.joinToString("\n") + "\n \n"
        assertEquals("<p>" + iceFarmLines.joinToString("<br>") + "</p>", render(iceFarm))
    }

    @Test
    fun `Windows line endings break lines the same way`() {
        assertEquals("<p>one<br>two</p>", render("one\r\ntwo"))
    }

    // --- Lists -----------------------------------------------------------------------------------

    @Test
    fun `the drowned farm's steps are a list with the kelp step nested under the third`() {
        val drowned = """
            * The farm must be built in a River biome; the soul sand blocks should be as far as possible within the biome.
            * Align schematic height such that soul sand is at y62.
            * Use temporary blocks to form a layer of water sources at the top, remove the temporary blocks, and let the water flow down.
               * Use kelp along the sides to convert the flowing water to sources.
        """.trimIndent()
        assertEquals(
            "<ul class=\"design-description__list\">" +
                "<li>The farm must be built in a River biome; the soul sand blocks should be as far as possible within the biome.</li>" +
                "<li>Align schematic height such that soul sand is at y62.</li>" +
                "<li>Use temporary blocks to form a layer of water sources at the top, remove the temporary blocks, and let the water flow down." +
                "<ul class=\"design-description__list\"><li>Use kelp along the sides to convert the flowing water to sources.</li></ul>" +
                "</li></ul>",
            render(drowned)
        )
    }

    @Test
    fun `a label with a colon followed by a list needs no blank line between them`() {
        val text = "Positives:\n- Cheap\n- Fast\nNegatives:\n- Loud"
        assertEquals(
            "<p>Positives:</p>" +
                "<ul class=\"design-description__list\"><li>Cheap</li><li>Fast</li></ul>" +
                "<p>Negatives:</p>" +
                "<ul class=\"design-description__list\"><li>Loud</li></ul>",
            render(text)
        )
    }

    @Test
    fun `positives and negatives separated by a blank line are two lists`() {
        val text = "Positives:\n- Cheap\n- Fast\n\nNegatives:\n- Loud"
        assertEquals(
            "<p>Positives:</p>" +
                "<ul class=\"design-description__list\"><li>Cheap</li><li>Fast</li></ul>" +
                "<p>Negatives:</p>" +
                "<ul class=\"design-description__list\"><li>Loud</li></ul>",
            render(text)
        )
    }

    @Test
    fun `a numbered list is an ordered list, and keeps a start number other than one`() {
        assertEquals(
            "<ol class=\"design-description__list\"><li>First</li><li>Second</li></ol>",
            render("1. First\n2. Second")
        )
        assertEquals(
            "<ol class=\"design-description__list\" start=\"3\"><li>Third</li></ol>",
            render("3. Third")
        )
    }

    @Test
    fun `a four-space indent is text, not a code block`() {
        assertEquals("<p>indented</p>", render("    indented"))
    }

    // --- Emphasis and headings -------------------------------------------------------------------

    @Test
    fun `bold and italic`() {
        assertEquals("<p><strong>bold</strong> and <em>italic</em></p>", render("**bold** and *italic*"))
    }

    @Test
    fun `headings sit one level below the page's own sections`() {
        assertEquals(
            "<h3 class=\"design-description__heading\">Build instructions</h3>" +
                "<h4 class=\"design-description__heading design-description__heading--minor\">Positives</h4>",
            render("## Build instructions\n### Positives")
        )
    }

    @Test
    fun `heading levels outside the subset are clamped into it`() {
        assertEquals("<h3 class=\"design-description__heading\">Top</h3>", render("# Top"))
        assertEquals(
            "<h4 class=\"design-description__heading design-description__heading--minor\">Deep</h4>",
            render("##### Deep")
        )
    }

    @Test
    fun `quotes, rules and fenced code are shown as the text they are`() {
        assertEquals("<p>&gt; quoted</p>", render("> quoted"))
        // A fence is read as an inline code span, which is shown as text in single backticks.
        assertEquals("<p>`code`</p>", render("```\ncode\n```"))
        assertEquals("<p>a `x`</p>", render("a `x`"))
    }

    @Test
    fun `a separator line is text, and does not turn the line above it into a heading`() {
        assertEquals("<p>Positives<br>---</p>", render("Positives\n---"))
        assertEquals("<p>a</p><p>- - -</p>", render("a\n\n- - -"))
        assertEquals("<p>***</p>", render("***"))
        assertEquals("<p>___</p>", render("___"))
    }

    // --- Links -----------------------------------------------------------------------------------

    @Test
    fun `a Markdown link opens in a new tab and is marked as user content`() {
        assertEquals(
            "<p>See <a href=\"https://youtu.be/abc\" $link>the video</a></p>",
            render("See [the video](https://youtu.be/abc)")
        )
    }

    @Test
    fun `a bare URL is made clickable`() {
        assertEquals(
            "<p>From <a href=\"https://discord.com/channels/1/2/3\" $link>https://discord.com/channels/1/2/3</a>.</p>",
            render("From https://discord.com/channels/1/2/3.")
        )
    }

    @Test
    fun `http links are allowed too`() {
        assertEquals(
            "<p><a href=\"http://example.com\" $link>x</a></p>",
            render("[x](http://example.com)")
        )
    }

    @Test
    fun `an image is a link to the picture, never an embedded one`() {
        assertEquals(
            "<p><a href=\"https://i.imgur.com/a.png\" $link>the farm</a></p>",
            render("![the farm](https://i.imgur.com/a.png)")
        )
    }

    // --- Hostile input ---------------------------------------------------------------------------

    @Test
    fun `raw HTML is escaped and shown as text`() {
        val html = render("<script>alert(1)</script>\n<img src=x onerror=alert(1)>")
        assertEquals(
            "<p>&lt;script&gt;alert(1)&lt;/script&gt;<br>&lt;img src=x onerror=alert(1)&gt;</p>",
            html
        )
    }

    @Test
    fun `a link with any scheme but http or https is shown as text`() {
        listOf(
            "javascript:alert(1)",
            "JaVaScRiPt:alert(1)",
            "data:text/html;base64,PHNjcmlwdD4=",
            "mailto:a@b.com",
            "discord://discord.com/x",
            "/relative",
            "//evil.com",
            "vbscript:msgbox",
        ).forEach { destination ->
            val html = render("[click]($destination)")
            assertFalse(html.contains("<a"), "made a link of $destination: $html")
            assertTrue(html.contains("click"), "lost the link text for $destination: $html")
        }
    }

    @Test
    fun `a reference link to a javascript URL is shown as text`() {
        val html = render("[click][1]\n\n[1]: javascript:alert(1)")
        assertFalse(html.contains("<a"), html)
    }

    @Test
    fun `an angle-bracket autolink with another scheme is shown as text`() {
        val html = render("<javascript:alert(1)>")
        assertFalse(html.contains("<a"), html)
    }

    @Test
    fun `quotes in a URL cannot break out of the attribute`() {
        val html = render("[x](https://e.com/\"onmouseover=alert(1))")
        assertFalse(html.contains("\"onmouseover"), html)
    }

    @Test
    fun `an email address is not made a mailto link`() {
        assertEquals("<p>Mail a@b.com</p>", render("Mail a@b.com"))
    }
}
