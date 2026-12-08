package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-804 — Materials once a design is built more than one way (board WA3): one row per way to
 * build it, each with the upload, review and list MCO-463 put inside the way's block.
 */
class DesignWayMaterialsTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun form(data: String) = json.decodeFromString(DesignFormData.serializer(), data)

    private val cobblestoneFarm = form(
        """{"productionModes":[
            {"name":"4 modules","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":924000},
             "requirements":{"minecraft:cobblestone":1600,"minecraft:hopper":256}},
            {"name":"1 module","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":231000}}
        ]}"""
    )

    private fun render(
        data: DesignFormData,
        files: List<DesignFormFile> = emptyList(),
        itemNames: Map<String, String> = emptyMap(),
    ) = createHTML().div { designMaterialsField(DesignForm(ideaId = null, data = data, files = files), itemNames) }

    private fun rows(html: String) = html.split("<div class=\"matway\"").drop(1)

    @Test
    fun `a design built two ways has a row per way, the hint, and no single list`() {
        val html = render(cobblestoneFarm)

        assertContains(html, "One list for each way to build it. An import asks which one.")
        assertEquals(2, rows(html).size)
        assertFalse(html.contains("id=\"draft-item-list\""), "no list that is no way's")
    }

    @Test
    fun `each row uploads into its own way's list, and its input is named`() {
        // The input once shipped with no `name`, so htmx posted an empty multipart (MCO-463).
        val rows = rows(render(cobblestoneFarm))

        rows.forEachIndexed { index, row ->
            val upload = Regex("""<input type="file"[^>]*>""").findAll(row).single().value
            assertContains(upload, "name=\"litematicFile\"")
            assertContains(upload, "/designs/create/litematic?mode=$index")
            assertContains(upload, "hx-target=\"#mode-materials-$index\"")
            // The way's name rides along, for the review's Add (WR1).
            assertContains(upload, "[name='productionMode[$index][name]']")
            assertContains(row, "id=\"litematic-review-mode-materials-$index\"")
        }
    }

    @Test
    fun `each list is submitted under its own way's index, with names`() {
        val html = render(cobblestoneFarm, itemNames = mapOf("minecraft:cobblestone" to "Cobblestone (Block)"))

        assertContains(html, "name=\"modeRequirements[0][minecraft:cobblestone]\"")
        assertContains(html, "name=\"modeRequirements[0][minecraft:hopper]\"")
        assertContains(html, ">Cobblestone × 1600<")
        assertFalse(html.contains("modeRequirements[1]["))
    }

    @Test
    fun `a row without a list offers its drop zone by the way's name, or as this way's`() {
        val named = rows(render(cobblestoneFarm))[1]
        assertContains(named, "Drop 1 module's .litematic files")

        val unnamed = rows(render(form("""{"productionModes":[
            {"name":"","kind":"BUILD_TIME","rates":{},"requirements":{"minecraft:stone":1}},
            {"name":"","kind":"BUILD_TIME","rates":{}}]}""")))
        assertContains(unnamed[0], "Way 1, not named yet")
        assertContains(unnamed[1], "Way 2, not named yet")
        assertContains(unnamed[1], "Drop this way's .litematic files")
    }

    @Test
    fun `a row says which file its list came from`() {
        val file = DesignFormFile(UUID.randomUUID(), "cobblestone-4-modules.litematic", variant = null, variantIndex = "0")
        val rows = rows(render(cobblestoneFarm, files = listOf(file)))

        // The summary is filled by the server's handler; the render passes the file to it.
        assertTrue(rows[0].contains("id=\"draft-materials-summary-0\""))
        assertEquals("From cobblestone-4-modules.litematic.", fromLine(listOf(file.name)))
        assertEquals("From a.litematic and b.litematic.", fromLine(listOf("a.litematic", "b.litematic")))
    }

    @Test
    fun `a way to run it has no row`() {
        val html = render(form("""{"productionModes":[
            {"name":"Max speed","kind":"RUNTIME","rates":{"minecraft:ice":1}},
            {"name":"4 modules","kind":"BUILD_TIME","rates":{},"requirements":{"minecraft:stone":1}},
            {"name":"1 module","kind":"BUILD_TIME","rates":{}}]}"""))

        val rows = rows(html)
        assertEquals(listOf("1", "2"), rows.map { Regex("""data-mode-index="(\d+)"""").find(it)!!.groupValues[1] })
    }

    @Test
    fun `one way to run it keeps the one list`() {
        val html = render(form("""{"itemRequirements":{"minecraft:stone":64},"productionModes":[{"name":"","rates":{"minecraft:ice":1}}]}"""))

        assertContains(html, "id=\"draft-item-list\"")
        assertTrue(rows(html).isEmpty())
    }
}
