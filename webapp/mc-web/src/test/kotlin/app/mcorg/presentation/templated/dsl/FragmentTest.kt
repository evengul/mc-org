package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.span
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class FragmentTest {

    @Test
    fun `the throwaway wrapper is removed at both ends`() {
        // MCO-717: pretty-printed output ended in "</div>\n", so the close tag was left behind.
        val html = flowFragment {
            div { id = "first" }
            span { +"second" }
        }

        assertEquals("""<div id="first"></div><span>second</span>""", html)
    }
}
