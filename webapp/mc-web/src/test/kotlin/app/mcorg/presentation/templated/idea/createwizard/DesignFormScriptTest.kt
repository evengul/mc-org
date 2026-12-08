package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlinx.html.div
import kotlinx.html.stream.createHTML

/**
 * `design-form.js` is static (MCO-549): what it used to have interpolated by the server it now
 * either reads from the page or names as a constant. The constants are pinned here, and the
 * placeholders are checked to reach the page through the templates that carry them.
 */
class DesignFormScriptTest {

    private val script = javaClass.getResource("/static/scripts/design-form.js")!!.readText()

    @Test
    fun `the ids the script names are the ones the form renders`() {
        assertContains(script, "const MATERIALS_ID = '$DESIGN_MATERIALS_ID';")
        assertContains(script, "const MATERIALS_SUMMARY_ID = '$MATERIALS_SUMMARY_ID';")
        assertContains(script, "const MATERIAL_LIST_ID = '${MaterialListScope(null).listId}';")
    }

    @Test
    fun `a search sends its own value as q and the range as plain JSON`() {
        val html = createHTML().div { draftItemSearchCombo("requirements", MinecraftVersionRange.Unbounded) }
        assertContains(html, "name=\"q\"")
        assertContains(html, "hx-vals=\"{&quot;versionRangeType&quot;:&quot;unbounded&quot;,&quot;versionFrom&quot;:&quot;&quot;,&quot;versionTo&quot;:&quot;&quot;}\"")
        assertFalse(html.contains("js:"), "htmx evaluates nothing (MCO-790)")
    }

    @Test
    fun `the material row template names its placeholder and renders the server's row`() {
        val html = createHTML().div {
            draftItemRequirementFields(app.mcorg.pipeline.idea.form.DesignFormData(), emptyMap(), MaterialsSummary.EMPTY)
        }
        val template = html.substringAfter("<template data-material-row-template=\"\" data-item-token=\"$ITEM_TOKEN\">").substringBefore("</template>")
        assertContains(template, "id=\"${MaterialListScope(null).rowId(ITEM_TOKEN)}\"")
        assertContains(template, "name=\"${MaterialListScope(null).fieldName(ITEM_TOKEN)}\"")
        assertContains(template, "data-remove-closest=\"li\"")
    }
}
