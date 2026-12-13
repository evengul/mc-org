package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.idea.source.DesignSource
import app.mcorg.pipeline.idea.source.RedenMc
import app.mcorg.pipeline.idea.source.SourceDesign
import app.mcorg.pipeline.idea.source.SourceHit
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** MCO-884, boards C1 and C3: the library button on a new design's title line. */
class DesignLibraryButtonTest {

    /** A second library, so the menu can be drawn before one exists. Never called. */
    private object Shelf : DesignSource {
        override val name = "Shelf"
        override val logoPath = "/static/images/sources/shelf.png"
        override fun keyOf(url: String): String? = null
        override fun pageUrl(key: String) = "https://shelf.example/$key"
        override suspend fun search(query: String): Result<AppFailure, List<SourceHit>> = error("not called")
        override suspend fun design(key: String): Result<AppFailure, SourceDesign> = error("not called")
        override fun isPreviewImage(url: String) = false
        override suspend fun previewImage(url: String): Result<AppFailure, ByteArray> = error("not called")
    }

    @Test
    fun `one library is a neutral button naming it, with its logo, that posts the form for its search`() {
        val html = createHTML().div { designLibraryButton(listOf(RedenMc)) }
        assertContains(html, """id="$DESIGN_LIBRARY_BUTTON_ID"""")
        assertContains(html, "btn--secondary")
        assertContains(html, ">From RedenMC<")
        assertContains(html, RedenMc.logoPath)
        assertContains(html, """hx-post="$DESIGN_LIBRARY_OPEN_URL"""")
        assertContains(html, """hx-vals="{&quot;library&quot;:&quot;RedenMC&quot;}"""")
        assertFalse(html.contains("np-menu"), "one library needs no menu")
    }

    @Test
    fun `two libraries are the project menu's dropdown, a door per library in their order`() {
        val html = createHTML().div { designLibraryButton(listOf(RedenMc, Shelf)) }
        assertContains(html, """<details class="np-menu" id="$DESIGN_LIBRARY_BUTTON_ID"""")
        assertContains(html, "From a library")
        assertEquals(2, Regex("""class="np-menu__door"""").findAll(html).count())
        assertEquals(2, Regex("""hx-post="$DESIGN_LIBRARY_OPEN_URL"""").findAll(html).count())
        assertContains(html, "&quot;library&quot;:&quot;Shelf&quot;")
        assert(html.indexOf(">RedenMC<") < html.indexOf(">Shelf<"))
    }

    @Test
    fun `no library draws nothing`() {
        assertEquals("<div></div>", createHTML().div { designLibraryButton(emptyList()) }.trim())
    }
}
