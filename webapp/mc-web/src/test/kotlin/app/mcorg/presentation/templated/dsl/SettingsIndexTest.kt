package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.p
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

/** MCO-731: the index shows on a page with three sections or more, and only then. */
class SettingsIndexTest {

    private fun render(count: Int): String = createHTML().div {
        settingsLayout(List(count) { SettingsIndexItem("s$it", "Section $it") }) {
            repeat(count) { settingsSection("s$it", "Section $it") { p { +"body" } } }
        }
    }

    @Test
    fun `three sections get an index of jump links`() {
        val html = render(3)
        assertContains(html, "class=\"settings-index\"")
        assertContains(html, "href=\"#s0\"")
        assertContains(html, "href=\"#s2\"")
        assertContains(html, "id=\"s1\"")
        assertContains(html, "settings-layout--indexed")
    }

    @Test
    fun `two sections get none`() {
        val html = render(2)
        assertFalse(html.contains("settings-index"))
        assertContains(html, "id=\"s1\"")
    }
}
