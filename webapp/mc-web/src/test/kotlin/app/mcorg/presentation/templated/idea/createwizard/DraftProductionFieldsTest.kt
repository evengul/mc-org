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
     * Since MCO-417 the section carries a `<template>` holding the block a new mode is cloned from —
     * inert markup that always has a name field, because a second mode always gets one — and since
     * MCO-549 the rows a picked item makes. Leaving them in makes "one mode is never called a mode"
     * unfalsifiable.
     */
    private fun markup(data: String, itemNames: Map<String, String> = emptyMap()) = render(data, itemNames)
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
            """{"versions":{"type":"some","ranges":[
                    {"from":{"type":"app.mcorg.domain.model.minecraft.MinecraftVersion.Release","major":1,"minor":21,"patch":0}}
                ]},
                "productionModes":[{"name":"","rates":{}}]}"""
        )

        // Plain JSON, attribute-escaped: htmx evaluates no `js:` (MCO-790).
        assertContains(html, "&quot;versionRangeType&quot;:&quot;lowerBounded&quot;")
        assertContains(html, "&quot;versionFrom&quot;:&quot;1.21.0&quot;")
    }

    @Test
    fun `a new way to run it is cloned from a server-rendered template, not built in JS`() {
        // The template carries a real combo — same hx-vals, same version range — so a way added
        // client-side searches exactly like the ones rendered with the page. A way to build it is
        // added by the server instead (MCO-804): it brings a row in Materials.
        val html = render("""{"productionModes":[{"name":"","rates":{}}]}""")

        assertContains(html, "id=\"production-mode-template-RUNTIME\"")
        assertFalse(html.contains("production-mode-template-BUILD_TIME"))
        assertContains(html, "hx-post=\"$ADD_WAY_TO_BUILD_IT_URL\"")
        // The placeholder is named on the template, so design-form.js reads it rather than having
        // the server write it into the script (MCO-549).
        assertContains(html, "<template id=\"production-mode-template-RUNTIME\" data-mode-index-token=\"__MODE_INDEX__\">")
        assertContains(html, "name=\"productionMode[__MODE_INDEX__][kind]\"")
        assertFalse(html.contains("<script"), "the form's behaviour is design-form.js's, in the bundle")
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
    fun `a way's block holds no drop zone, review or list, which are in Materials (MCO-804)`() {
        val html = markup(fourVariants)

        assertFalse(html.contains("type=\"file\""), "no upload in What it makes")
        assertFalse(html.contains("litematic-review"), "no review slot")
        assertFalse(html.contains("modeRequirements["), "no list")
        // The closed row still says how much each list holds (MCO-803).
        assertContains(html, "2 materials, 1,856 items")
    }

    @Test
    fun `the way just added opens with the hint that the dropped list is the first way's (WA4)`() {
        val data = form("""{"productionModes":[
            {"name":"","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":924000},"requirements":{"minecraft:cobblestone":400}},
            {"name":"","kind":"BUILD_TIME","rates":{}}]}""")
        val html = createHTML().div { draftProductionFields(data, emptyMap(), openWay = 1, baseListHandedOver = true) }
            .replace(Regex("<template[\\s\\S]*?</template>"), "")
        val blocks = html.split("<details class=\"production-mode\"").drop(1)

        assertFalse(blocks[0].substringBefore(">").contains("open"), "the first way closes")
        assertContains(blocks[1].substringBefore(">"), "open")
        assertContains(blocks[1], "Name the first way too. The list you dropped is its list now.")
        assertFalse(blocks[0].contains("Name the first way too"))
        assertContains(blocks[0], "Way 1, not named yet")
        assertContains(blocks[1], "Way 2, not named yet")
    }

    @Test
    fun `the kind is carried explicitly rather than inferred from having a list`() {
        // A variant whose .litematic has not been dropped yet is still build-time; inferring from
        // the list would silently demote it on save.
        val html = markup("""{"productionModes":[{"name":"4 modules","kind":"BUILD_TIME","rates":{}}]}""")

        assertContains(html, "name=\"productionMode[0][kind]\" value=\"BUILD_TIME\"")
    }

    @Test
    fun `two ways to build it compare their lists without opening either`() {
        // 400 against 1,600 is the check that catches dropping the same file into two variants
        // when four downloads look alike. Since MCO-803 it is the closed row's third line.
        val html = markup(fourVariants)

        assertContains(html, "1 material, 400 items")
        assertContains(html, "2 materials, 1,856 items")
        assertContains(html, "Ways to build it")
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

    // ---------------------------------------------------------------------------------------
    // MCO-803 — ways as rows, one open at a time.

    private val treeFarm = """{"productionModes":[
        {"name":"Oak Mode","rates":{"minecraft:oak_log":48000}},
        {"name":"Birch Mode","rates":{"minecraft:birch_log":57700}},
        {"name":"Spruce Mode","rates":{"minecraft:spruce_log":37600}},
        {"name":"Jungle Mode","rates":{"minecraft:jungle_log":46300}},
        {"name":"Acacia Mode","rates":{"minecraft:acacia_log":45200}},
        {"name":"Cherry Mode","rates":{"minecraft:cherry_log":71700}},
        {"name":"Azalea Mode","rates":{"minecraft:oak_log":38100}}
    ]}"""

    private fun rows(html: String) = Regex("""<details class="production-mode[^"]*"[^>]*>""").findAll(html).map { it.value }.toList()

    @Test
    fun `the tree farm is seven closed rows, in stored order, with their names and rates (WA1)`() {
        val html = markup(treeFarm, mapOf("minecraft:cherry_log" to "Cherry Log", "minecraft:oak_log" to "Oak Log"))

        val rows = rows(html)
        assertEquals(7, rows.size)
        rows.forEach {
            assertContains(it, "name=\"production-ways\"", message = "one shared name, so one is open at a time")
            assertFalse(it.contains(" open"), "all closed: $it")
        }
        val titles = Regex("""class="production-mode__title">([^<]*)<""").findAll(html).map { it.groupValues[1] }.toList()
        assertEquals(listOf("Oak Mode", "Birch Mode", "Spruce Mode", "Jungle Mode", "Acacia Mode", "Cherry Mode", "Azalea Mode"), titles)
        assertContains(html, "Cherry Log 71,700 / hour")
        assertContains(html, "Oak Log 38,100 / hour")
        assertContains(html, "Ways to run it")
        (0..6).forEach { assertContains(html, "name=\"productionMode[$it][position]\" value=\"$it\"") }
    }

    @Test
    fun `every way has Move up, and the stylesheet hides it on the first`() {
        val html = markup(treeFarm)

        assertEquals(7, html.split("data-way-up").size - 1)
        assertContains(stylesheet(), ".production-mode:first-child .production-mode__up")
    }

    @Test
    fun `no way is marked by a badge or a side bar, only by its heading (MCO-659)`() {
        val html = markup(fourVariants)

        assertFalse(html.contains("badge"), "no chip on a way")
        assertFalse(html.contains("data-mode-kind"), "nothing left for a side bar to key off")
        assertFalse(stylesheet().contains("data-mode-kind"), "the left-border rule is gone")
    }

    @Test
    fun `ways to run it come first, and their positions follow what is shown`() {
        // A design with both kinds is not drawn yet; until it is, each kind keeps its own rows and
        // the saved order follows the page, so Move up never fights an order nobody can see.
        val html = markup("""{"productionModes":[
            {"name":"4 modules","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":924000}},
            {"name":"Fast","rates":{"minecraft:cobblestone":5000}}
        ]}""")

        assertTrue(html.indexOf("Fast") < html.indexOf("4 modules"))
        assertContains(html, "name=\"productionMode[1][position]\" value=\"0\"")
        assertContains(html, "name=\"productionMode[0][position]\" value=\"1\"")
    }

    @Test
    fun `a way with no name reads as the way it will be saved as, muted`() {
        val html = markup("""{"productionModes":[
            {"name":"Fast","rates":{"minecraft:ice":1}},
            {"name":"","rates":{"minecraft:ice":2}}
        ]}""")

        assertContains(html, "production-mode__title--unset\">Way 2, not named yet<")
    }

    @Test
    fun `one way is no row, but open with its summary hidden and its name unseen`() {
        val html = markup("""{"productionModes":[{"name":"","rates":{"minecraft:ice":71000}}]}""")

        val row = rows(html).single()
        assertContains(row, "production-mode--alone")
        assertContains(row, " open")
        assertContains(html, "production-ways-groups--alone")
    }

    @Test
    fun `the name's examples carry no em-dash`() {
        val html = render(fourVariants)

        assertContains(html, "placeholder=\"4 modules, or With storage\"")
        assertContains(html, "placeholder=\"Max speed, or Skeletons only\"")
        assertFalse(html.contains("How it is"), "the old placeholders are gone, script included")
    }

    private fun stylesheet(): String =
        javaClass.getResource("/static/styles/pages/idea-wizard.css")!!.readText()

    @Test
    fun `Remove this way is a hook for the bundle, and each way carries its note and Keep (MCO-805, WR2)`() {
        val html = markup(
            """{"productionModes":[
                {"name":"4 modules","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":924000}},
                {"name":"1 module","kind":"BUILD_TIME","rates":{"minecraft:cobblestone":231000}}
            ]}"""
        )

        assertEquals(2, Regex("data-way-remove").findAll(html).count())
        assertEquals(2, Regex("data-way-keep").findAll(html).count())
        assertEquals(2, Regex("production-mode__gone-line").findAll(html).count())
        assertFalse(html.contains("onclick=\"removeProductionMode"), "no inline script on Remove")
    }

    // --- Experience (MCO-834) ---

    @Test
    fun `an experience row asks for points, and the summary says points`() {
        val html = markup("""{"productionModes":[{"name":"","rates":{"minecraft:cod":2000,"seam:experience":100000}}]}""")

        assertContains(html, "Experience")
        assertContains(html, "Points per hour")
        assertContains(html, "Experience 100,000 points / hour")
    }

    @Test
    fun `only the Makes search offers experience, never Uses`() {
        val html = markup("""{"productionModes":[{"name":"","rates":{}}]}""")

        assertEquals(1, Regex("offerExperience").findAll(html).count(), "one way, one Makes search")
        assertContains(html.substringAfter("production-uses__add"), "versionRangeType")
        assertFalse(html.substringAfter("production-uses__add").substringBefore("production-uses__another").contains("offerExperience"))
    }
}
