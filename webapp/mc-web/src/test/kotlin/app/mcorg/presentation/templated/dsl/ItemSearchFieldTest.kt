package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The item search's field, as every search in the app renders it. What item-search.js and
 * item-search.css rely on is pinned here, against the rendered HTML rather than the source.
 */
class ItemSearchFieldTest {

    private fun render(block: kotlinx.html.DIV.() -> Unit) = createHTML().div { block() }

    @Test
    fun `the input searches into its own results list, with the class the combo's pick reads`() {
        val html = render { itemSearchField(resultsId = "r-1", inputId = "i-1") }

        assertTrue(html.contains("""class="form-control item-search-input""""), html)
        assertTrue(html.contains("""id="i-1""""), html)
        assertTrue(html.contains("""name="q""""), html)
        assertTrue(html.contains("""hx-get="/items/search""""), html)
        assertTrue(html.contains("""hx-target="#r-1""""), html)
        assertTrue(html.contains("""<div class="item-search-results" id="r-1"></div>"""), html)
    }

    @Test
    fun `the clear is a plain button after the input, so it neither submits nor shows while empty`() {
        val html = render { itemSearchField(resultsId = "r-1") }

        // `.item-search-field > input:placeholder-shown + .item-search-clear` hides it: the button
        // must follow the input directly, and the placeholder must not be blank.
        assertTrue(Regex("""<input [^>]*placeholder="[^"]+"[^>]*><button type="button" class="item-search-clear"""").containsMatchIn(html), html)
        assertTrue(html.contains("""aria-label="Clear search""""), html)
        // An icon, not the character: the checklist keeps "×" out of its rows (ChecklistPageTest).
        assertTrue(html.contains("<svg"), html)
        assertFalse(html.contains("×"), html)
    }

    @Test
    fun `a host's own attributes and version range reach the input and the list`() {
        val html = render {
            itemSearchField(
                resultsId = "r-1",
                searchVals = """{"versionFrom":"26.4"}""",
                inputClasses = "form-control",
                results = { attributes["data-swap-url"] = "/x" },
            )
        }

        assertTrue(html.contains("""hx-vals="{&quot;versionFrom&quot;:&quot;26.4&quot;}""""), html)
        assertTrue(html.contains("""data-swap-url="/x""""), html)
        assertFalse(html.contains("item-search-input"), html)
    }
}
