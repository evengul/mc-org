package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.pipeline.idea.form.DesignFormData
import kotlinx.serialization.json.Json
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-412 — the productions section of the idea form.
 *
 * Two behaviours worth pinning: modes stay out of sight until there are two, and the farm
 * recommendation appears exactly when it is true.
 */
class DraftProductionFieldsTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun form(data: String) = json.decodeFromString(DesignFormData.serializer(), data)

    private fun render(data: String, itemNames: Map<String, String> = emptyMap()) =
        createHTML().div { draftProductionFields(form(data), itemNames) }

    /**
     * The markup a reader actually sees, with two things cut out.
     *
     * The inline script mentions every class it manipulates, so asserting a class is *absent* from
     * the whole document would match the script and never fail. Since MCO-417 the section also
     * carries a `<template>` holding the block a new mode is cloned from — inert markup that always
     * has a name field, because a second mode always gets one. Leaving it in makes
     * "one mode is never called a mode" unfalsifiable in the same way.
     */
    private fun markup(data: String, itemNames: Map<String, String> = emptyMap()) = render(data, itemNames)
        .substringBefore("<script")
        .replace(Regex("<template[\\s\\S]*?</template>"), "")

    private fun isRecommendationVisible(html: String): Boolean {
        val marker = html.substringAfter("id=\"production-recommendation\"", "")
        return html.contains("production-recommendation") &&
            !html.substringBefore("id=\"production-recommendation\"").takeLast(120)
                .contains("production-recommendation--hidden") &&
            marker.isNotEmpty()
    }

    @Test
    fun `one mode is never called a mode`() {
        // The name is submitted blank and becomes "Default" on save; the author never sees either.
        val html = markup("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        assertContains(html, "productionMode[0][name]")
        assertContains(html, "type=\"hidden\"")
        assertFalse(html.contains("production-mode__name"))
    }

    @Test
    fun `a second mode brings names to both`() {
        val html = markup(
            """{"productionModes":[
                {"name":"Max speed","rates":{"minecraft:ice":62000}},
                {"name":"Slowed","rates":{"minecraft:ice":18000}}
            ]}"""
        )

        assertContains(html, "Max speed")
        assertContains(html, "Slowed")
        assertTrue(html.split("production-mode__name").size - 1 >= 2)
    }

    @Test
    fun `existing rates come back as removable rows`() {
        val html = render("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        assertContains(html, "productionRate[0][minecraft:ice]")
        assertContains(html, "71000")
    }

    @Test
    fun `a saved rate row reads as the item's name, while still submitting its id (MCO-445)`() {
        val html = markup(
            """{"productionModes":[{"name":"","rates":{"minecraft:redstone":2400,"minecraft:retired_thing":null}}]}""",
            itemNames = mapOf("minecraft:redstone" to "Redstone Dust (Item)"),
        )

        // The name, with the rate typed in place on its row (MCO-442).
        assertContains(html, "<span class=\"production-rate__name\">Redstone Dust</span>")
        assertContains(html, "value=\"2400\"")
        // Not in the catalog any more: still readable, not blank, and an unmeasured rate is empty.
        assertContains(html, "<span class=\"production-rate__name\">Retired Thing</span>")
        assertFalse(html.contains("(Item)"))
        assertContains(html, "name=\"productionRate[0][minecraft:redstone]\"")
    }

    @Test
    fun `a build-time variant's saved materials read as names too (MCO-445)`() {
        val html = markup(
            """{"productionModes":[{"name":"","rates":{}},
                {"name":"4 modules","kind":"BUILD_TIME","rates":{},"requirements":{"minecraft:cobblestone":1600}}]}""",
            itemNames = mapOf("minecraft:cobblestone" to "Cobblestone (Block)"),
        )

        assertContains(html, ">Cobblestone × 1600<")
        assertContains(html, "name=\"modeRequirements[1][minecraft:cobblestone]\"")
    }

    @Test
    fun `a rate row carries the item id the add script de-duplicates on`() {
        // Without it, re-adding an item that came back from a saved draft appends a second hidden
        // input with the same name — and the parser takes the first, so the correction is lost.
        val html = markup("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        assertContains(html, "data-item-id=\"minecraft:ice\"")
    }

    @Test
    fun `the only mode keeps a name it was given`() {
        // Two modes, then the rates are deleted from one: the survivor is alone and loses its name
        // field, but writing "" into the hidden input would rename it Default on the next save.
        val html = markup("""{"productionModes":[{"name":"Max speed","rates":{"minecraft:ice":71000}}]}""")

        assertFalse(html.contains("production-mode__name"), "one mode is still never called a mode")
        assertContains(html, "value=\"Max speed\"")
    }

    @Test
    fun `each mode gets its own catalog search, scoped so they cannot collide (MCO-417)`() {
        // The whole reason productions shipped with a raw text field: /items/search hardcodes a
        // global selectSearchedItem, and one set of element ids cannot serve two modes at once.
        val html = markup(
            """{"productionModes":[
                {"name":"Max speed","rates":{"minecraft:ice":62000}},
                {"name":"Slowed","rates":{"minecraft:ice":18000}}
            ]}"""
        )

        assertContains(html, "item-search-results-production-0")
        assertContains(html, "item-search-results-production-1")
        // And one for what each mode uses (MCO-452), scoped apart from the Makes one.
        assertContains(html, "item-search-results-use-0")
        assertContains(html, "item-search-results-use-1")
        assertEquals(4, html.split("hx-get=\"/items/search\"").size - 1, "two searches per mode: makes and uses")
    }

    @Test
    fun `the search respects the draft's version range`() {
        // Otherwise it offers items the idea claims not to work with.
        val html = markup(
            """{"versionRange":{
                    "type":"app.mcorg.domain.model.minecraft.MinecraftVersionRange.LowerBounded",
                    "from":{"type":"app.mcorg.domain.model.minecraft.MinecraftVersion.Release","major":1,"minor":21,"patch":0}
                },
                "productionModes":[{"name":"","rates":{}}]}"""
        )

        assertContains(html, "versionRangeType: 'lowerBounded'")
        assertContains(html, "versionFrom: '1.21.0'")
    }

    @Test
    fun `a new mode is cloned from a server-rendered template, not built in JS`() {
        // The template carries a real combo — same hx-vals, same version range — so a mode added
        // client-side searches exactly like the ones rendered with the page.
        //
        // One template per kind since MCO-463: the build-time block brings a whole materials upload
        // with its own hx-* attributes, so the two differ by more than a flag.
        val html = render("""{"productionModes":[{"name":"","rates":{}}]}""")

        assertContains(html, "id=\"production-mode-template-RUNTIME\"")
        assertContains(html, "id=\"production-mode-template-BUILD_TIME\"")
        assertContains(html, "__MODE_INDEX__")
        assertContains(html, "htmx.process(block)")
    }

    // ---------------------------------------------------------------------------------------
    // MCO-463 — the build-time variant block.

    private val fourVariants = """{"productionModes":[
        {"name":"1 module","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":231000},
         "requirements":{"minecraft:cobblestone":400}},
        {"name":"4 modules","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":924000},
         "requirements":{"minecraft:cobblestone":1600,"minecraft:hopper":256}}
    ]}"""

    @Test
    fun `a build-time variant gets its own litematic upload, scoped to that mode`() {
        // Per mode rather than one batch at submit: each request stays inside the whole-upload file
        // and byte budget instead of multiplying it by the variant count.
        val html = markup(fourVariants)

        assertContains(html, "/designs/create/litematic?mode=0")
        assertContains(html, "/designs/create/litematic?mode=1")
        assertContains(html, "#mode-materials-0")
        assertContains(html, "#mode-materials-1")
    }

    @Test
    fun `the variant's file input is named, or nothing is uploaded at all`() {
        // Found in a browser, not here: the input first shipped with no `name`, and a form control
        // without one is never submitted — so HTMX posted an empty multipart and the endpoint
        // answered 422. A render test asserting only the hx-post URL passed the whole time.
        val html = markup(fourVariants)
        val uploads = Regex("""<input type="file"[^>]*>""").findAll(html).toList()

        assertEquals(2, uploads.size, "one upload per build-time variant")
        uploads.forEach { assertContains(it.value, "name=\"litematicFile\"") }
    }

    @Test
    fun `each variant's materials are submitted under its own index`() {
        val html = markup(fourVariants)

        assertContains(html, "modeRequirements[0][minecraft:cobblestone]")
        assertContains(html, "modeRequirements[1][minecraft:cobblestone]")
        assertContains(html, "modeRequirements[1][minecraft:hopper]")
    }

    @Test
    fun `the kind is carried explicitly rather than inferred from having a list`() {
        // A variant whose .litematic has not been dropped yet is still build-time; inferring from
        // the list would silently demote it on save.
        val html = markup("""{"productionModes":[{"name":"4 modules","kind":"BUILD_TIME","rates":{}}]}""")

        assertContains(html, "name=\"productionMode[0][kind]\" value=\"BUILD_TIME\"")
    }

    @Test
    fun `both variants stay on screen so their costs can be compared`() {
        // The reason these are stacked rather than tabbed: 400 against 1,600 is the check that
        // catches dropping the same file into two variants when four downloads look alike.
        val html = markup(fourVariants)

        assertContains(html, "1,600 cobblestone")
        assertContains(html, "400 cobblestone")
    }

    @Test
    fun `a variant with no materials yet says so rather than showing an empty disclosure`() {
        val html = markup("""{"productionModes":[{"name":"4 modules","kind":"BUILD_TIME","rates":{}}]}""")

        assertContains(html, "No materials yet")
    }

    @Test
    fun `a runtime mode gets no materials upload and no kind badge`() {
        // Runtime is the unmarked default — labelling it would put mode vocabulary in front of the
        // single-mode author that MCO-204 removed the form's nesting to protect.
        val html = markup("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        assertFalse(html.contains("modeRequirements["), "a runtime mode owns no material list")
        assertFalse(html.contains("production-mode__kind"), "runtime is the unmarked default")
        assertFalse(html.contains("litematic?mode="), "only a build-time variant uploads its own")
    }

    @Test
    fun `both ways of adding a mode are offered`() {
        val html = markup("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        assertContains(html, "It can be run another way")
        assertContains(html, "It can be built another way")
    }

    @Test
    fun `the free-text item field and its minecraft prefix are gone`() {
        // "Blue Ice" used to become minecraft:Blue Ice — accepted, matched nothing, and broke
        // import of the idea into every world.
        val html = render("""{"productionModes":[{"name":"","rates":{}}]}""")

        assertFalse(html.contains("production-item-search"), "the raw id field should be gone")
        assertFalse(html.contains("'minecraft:' +"), "nothing should be guessing a namespace")
    }

    @Test
    fun `a farm with no output is told what it costs them`() {
        // Recommended rather than required: an author who has seen a video but not built the farm
        // does not know the rate, and an invented number is worse than a missing one. So the note
        // states the consequence — MCO-294 matches farms by produced item.
        val html = render("""{"category":"FARM"}""")

        assertTrue(isRecommendationVisible(html))
        assertContains(html, "will not come up when a world needs that item")
    }

    @Test
    fun `the note goes once the farm declares output`() {
        val html = render("""{"category":"FARM","productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        assertFalse(isRecommendationVisible(html))
    }

    @Test
    fun `a storage system is not nagged about producing nothing`() {
        // Most builds produce nothing, and that is not a defect.
        assertFalse(isRecommendationVisible(render("""{"category":"STORAGE"}""")))
    }

    @Test
    fun `no category chosen yet means no advice about farms`() {
        assertFalse(isRecommendationVisible(render("{}")))
    }

    @Test
    fun `a way can be removed once there are two, never the only one`() {
        val one = markup("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")
        val two = markup("""{"productionModes":[{"name":"Fast","rates":{"minecraft:ice":71000}},{"name":"Slow","rates":{"minecraft:ice":9000}}]}""")

        // The templates a new way is cloned from always carry one, so count outside them.
        fun removes(html: String) = html.substringBefore("<template").split("Remove this way").size - 1
        assertEquals(0, removes(one))
        assertEquals(2, removes(two))
    }
}
