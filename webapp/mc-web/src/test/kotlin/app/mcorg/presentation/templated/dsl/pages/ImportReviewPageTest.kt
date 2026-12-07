package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.project.ImportWarning
import app.mcorg.pipeline.project.ImportWarningKind
import app.mcorg.pipeline.project.ImportWarnings
import app.mcorg.pipeline.project.ImportWizardStep
import app.mcorg.pipeline.project.ImportedRuntimeMode
import app.mcorg.pipeline.project.ResolvedRegion
import app.mcorg.pipeline.project.classifyImportWarnings
import app.mcorg.test.fixtures.TestDataFactory
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * MCO-398 — the import review's section grouping, rendered.
 *
 * These live here rather than in an IT because no real `.litematic` fixture has more than one
 * region (every file in `mc-nbt/src/test/resources/litematica` is single-region) and `mc-nbt`
 * is parse-only, so there is no way to synthesise a multi-region upload. The grouping is
 * therefore exercised where its input can be constructed directly.
 */
class ImportReviewPageTest {

    private val user = TestDataFactory.createTestTokenProfile()

    private fun item(id: String) = Item("minecraft:$id", id.replaceFirstChar { it.uppercase() })

    private fun render(
        requirements: Map<Item, Int>,
        regions: List<ResolvedRegion> = emptyList(),
        placedCounts: Map<String, Int> = emptyMap(),
        containerCounts: Map<String, Int> = emptyMap(),
        warnings: ImportWarnings = ImportWarnings(),
        origin: ImportOrigin = ImportOrigin.Schematic(listOf("build.litematic")),
        offerAlreadyBuilt: Boolean = false,
        production: Map<Item, Int> = emptyMap(),
        runtimeModes: List<ImportedRuntimeMode> = emptyList(),
        stackSizes: StackSizes = StackSizes.UNKNOWN,
        wizard: ImportWizardStep? = null,
    ) = importReviewPage(
        user = user,
        worldId = 1,
        worldName = "World",
        projectName = "Build",
        requirements = requirements,
        placedCounts = placedCounts,
        regions = regions,
        containerCounts = containerCounts,
        warnings = warnings,
        origin = origin,
        offerAlreadyBuilt = offerAlreadyBuilt,
        production = production,
        runtimeModes = runtimeModes,
        stackSizes = stackSizes,
        wizard = wizard,
    )

    private fun breadcrumb(html: String): String =
        html.substringAfter("<nav class=\"breadcrumb\"").substringBefore("</nav>")

    @Test
    fun `a review reached from a schematic reads Worlds, world, Review import`() {
        val crumb = breadcrumb(render(requirements = mapOf(item("glass") to 1)))
        assertContains(crumb, "href=\"/worlds\"")
        assertContains(crumb, ">World<")
        assertFalse(crumb.contains("Designs"))
        assertContains(crumb, "Review import")
    }

    @Test
    fun `a review reached from a design reads Designs, design, Review import`() {
        val crumb = breadcrumb(
            render(requirements = mapOf(item("glass") to 1), origin = ImportOrigin.Design(42, "Iron farm"))
        )
        assertContains(crumb, "href=\"/designs\"")
        assertContains(crumb, "href=\"/designs/42\"")
        assertContains(crumb, ">Iron farm<")
        assertFalse(crumb.contains("Worlds"))
        assertFalse(crumb.contains(">World<"))
    }

    private val frame = ResolvedRegion(
        name = "Functional frame",
        requirements = listOf(item("oak_planks") to 500, item("hopper") to 40),
    )
    private val shell = ResolvedRegion(
        name = "Display glass",
        requirements = listOf(item("glass") to 4000, item("oak_planks") to 200),
    )

    @Test
    fun `two regions render as two named sections with a header checkbox each`() {
        val html = render(
            requirements = mapOf(item("glass") to 4000, item("oak_planks") to 700, item("hopper") to 40),
            regions = listOf(frame, shell),
        )

        assertContains(html, "import-review__region")
        assertContains(html, "Functional frame")
        assertContains(html, "Display glass")
        assertEquals(
            2,
            Regex("import-review__region-include").findAll(html).count(),
            "one include-everything box per section",
        )
    }

    @Test
    fun `the largest section comes first`() {
        // A decorative shell is usually the biggest thing in the file and the one you strike,
        // so it should not be buried under the section you are definitely building.
        val html = render(
            requirements = mapOf(item("glass") to 4000, item("oak_planks") to 700, item("hopper") to 40),
            regions = listOf(frame, shell),
        )

        assertTrue(
            html.indexOf("Display glass") < html.indexOf("Functional frame"),
            "4,200 blocks of shell should sort above 540 of frame",
        )
    }

    @Test
    fun `an item in two sections renders once per section`() {
        val html = render(
            requirements = mapOf(item("oak_planks") to 700),
            regions = listOf(frame, shell),
        )

        assertEquals(
            2,
            Regex("""data-item-id="minecraft:oak_planks"""").findAll(html).count(),
            "500 in the frame and 200 in the shell are two separate decisions",
        )
        // The two rows must not collide on a DOM id, or both labels would target one box.
        assertContains(html, """id="include-0-minecraft-oak-planks"""")
        assertContains(html, """id="include-1-minecraft-oak-planks"""")
    }

    @Test
    fun `the materials field carries one row per rendered checkbox`() {
        val html = render(
            requirements = mapOf(item("glass") to 4000, item("oak_planks") to 700, item("hopper") to 40),
            regions = listOf(frame, shell),
        )

        // 4 rows across the two sections, not 3 distinct items — MCO-315's declared count has
        // to match the checkboxes or the server rejects the submission as truncated.
        assertContains(html, """value="v1;4;""")
    }

    @Test
    fun `the count line sums items and counts sections`() {
        val html = render(
            requirements = mapOf(item("glass") to 4000, item("oak_planks") to 700, item("hopper") to 40),
            regions = listOf(frame, shell),
        )

        // 4,200 of the shell + 540 of the frame: a sum, so a plain count (MCO-707 rule 3).
        assertContains(html, "4,740 of 4,740 items · 2 of 2 sections")
    }

    @Test
    fun `a single region renders with no section chrome at all`() {
        // Litematica names a lone region after the schematic, or leaves it "Unnamed" — every
        // real fixture does one or the other, so a header would wrap the whole list in noise.
        val html = render(
            requirements = mapOf(item("oak_planks") to 500),
            regions = listOf(ResolvedRegion("WiskeProSorter", listOf(item("oak_planks") to 500))),
        )

        assertFalse(html.contains("import-review__region"), "no section wrapper")
        assertFalse(html.contains("WiskeProSorter"), "and no header repeating the schematic name")
        assertContains(html, "500 of 500 items<")
    }

    @Test
    fun `a schematic with no regions renders exactly as before`() {
        val html = render(requirements = mapOf(item("oak_planks") to 500, item("hopper") to 40))

        assertFalse(html.contains("import-review__region"))
        assertContains(html, "540 of 540 items<")
        assertContains(html, """value="v1;2;""")
    }

    // --- Hard-capped rows (MCO-321) ---

    private val dragonEgg = Item("minecraft:dragon_egg", "Dragon Egg")

    @Test
    fun `a hard-capped row reaches the strip with its cap spelled out`() {
        // The world-eater case: 55 dragon eggs, one per TNT duper. The graph produces the item,
        // so nothing was said at all before — the plan simply told the user to break 55 of them.
        // A chip's hover text is not where "your world contains one of these" belongs.
        val html = render(
            requirements = mapOf(dragonEgg to 55, item("oak_planks") to 500),
            warnings = classifyImportWarnings(mapOf(dragonEgg to 55, item("oak_planks") to 500), null),
        )

        assertContains(html, "Hard limit in a world")
        assertContains(html, "Dragon Egg (55)")
        assertContains(html, "only from the first dragon")
        assertContains(html, "egg duplication")
        assertContains(html, "Limited supply", message = "and the row keeps its chip")
    }

    @Test
    fun `a hard-capped row is still included by default`() {
        // Unlike a creative-only row, this one is genuinely required — it is a duper component,
        // not decoration. Striking it would not give the user a build that works, so the warning
        // informs and nothing more.
        val html = render(
            requirements = mapOf(dragonEgg to 55),
            warnings = classifyImportWarnings(mapOf(dragonEgg to 55), null),
        )

        assertContains(html, "v1;1;minecraft:dragon_egg=55")
        assertFalse(html.contains("!minecraft:dragon_egg"), "an excluded row would carry the ! mark")
        assertContains(html, "checked=\"checked\"")
    }

    @Test
    fun `a capped row with nothing creative-only alongside it still gets a strip`() {
        // The reported import had zero blocked nodes, which is exactly why it went unnoticed:
        // the strip used to render only when there was something creative-only to say.
        val html = render(
            requirements = mapOf(dragonEgg to 50),
            warnings = classifyImportWarnings(mapOf(dragonEgg to 50), null),
        )

        assertContains(html, "class=\"callout import-review__warnings\"")
        assertFalse(html.contains("Not obtainable in survival"), "and says nothing it has no basis for")
    }

    @Test
    fun `an empty region is never offered as a section`() {
        val html = render(
            requirements = mapOf(item("oak_planks") to 500),
            regions = listOf(frame, ResolvedRegion("Air pocket", emptyList())),
        )

        assertFalse(html.contains("Air pocket"))
    }

    // --- Several files as one import (MCO-414) ---

    @Test
    fun `a file contributing one section is named by the file, not its region`() {
        // Litematica names a lone region after the schematic, so showing both would read as
        // "Sorter (nether) — Sorter (nether)". The file name is the part the user chose.
        val html = render(
            requirements = mapOf(item("oak_planks") to 700),
            regions = listOf(
                ResolvedRegion("Sorter", listOf(item("oak_planks") to 500), sourceFile = "Sorter"),
                ResolvedRegion("Sorter (nether)", listOf(item("oak_planks") to 200), sourceFile = "Sorter (nether)"),
            ),
        )

        assertContains(html, "Sorter (nether)")
        assertFalse(
            html.contains("Sorter (nether) — Sorter (nether)"),
            "the file should not be printed twice",
        )
    }

    @Test
    fun `regions sharing a name across files are told apart by their file`() {
        // The collision the issue calls out: two files can each hold a region called Main, and
        // "Main" twice in the section list is unreadable.
        val html = render(
            requirements = mapOf(item("oak_planks") to 300, item("glass") to 90),
            regions = listOf(
                ResolvedRegion("Main", listOf(item("oak_planks") to 200), sourceFile = "Overworld"),
                ResolvedRegion("Shell", listOf(item("oak_planks") to 100), sourceFile = "Overworld"),
                ResolvedRegion("Main", listOf(item("glass") to 90), sourceFile = "Nether"),
            ),
        )

        assertContains(html, "Overworld · Main")
        assertContains(html, "Overworld · Shell")
        // Nether contributed one section, so it is named by the file alone.
        assertContains(html, "Nether")
    }

    // --- stock vs structure (MCO-322) ---

    @Test
    fun `a fully stocked row is marked as container contents`() {
        val html = render(
            requirements = mapOf(item("redstone") to 3165, item("oak_planks") to 40),
            containerCounts = mapOf("minecraft:redstone" to 3165),
        )

        assertContains(html, "in containers")
        // Marked, not struck: the row is still checked and still in the list.
        assertContains(html, "minecraft:redstone=3165")
    }

    @Test
    fun `a partly stocked row says how much of it is stock`() {
        val html = render(
            requirements = mapOf(item("hopper") to 40),
            containerCounts = mapOf("minecraft:hopper" to 12),
        )

        assertContains(html, "12 in containers", message = "the count is what tells you the other 28 are structure")
    }

    @Test
    fun `a row with nothing in containers carries no marker`() {
        val html = render(requirements = mapOf(item("oak_planks") to 40))

        assertFalse(html.contains("in containers"))
        assertFalse(html.contains("import-review__stocked"))
    }

    @Test
    fun `a mostly stocked list says so above the rows`() {
        // The reported case in miniature: most of what looks like a build is what it is stocked
        // with. The chip is on one row of many; this is the part that gets read.
        val html = render(
            requirements = mapOf(item("redstone") to 3165, item("oak_planks") to 100),
            containerCounts = mapOf("minecraft:redstone" to 3165),
        )

        assertContains(html, "import-review__stocked-lead")
        assertContains(html, "96% of this list")
        assertContains(
            html,
            "3,165 items",
            message = "items, as the count line above means it: a sum of quantities (MCO-646)",
        )
        assertContains(html, "and not blocks it places")
    }

    @Test
    fun `the lead reports a proportion rather than warning about one`() {
        // A stocked container is normal — a shulker loader full of redstone is what a shulker
        // loader is. The callout treatment stays reserved for creative-only rows (MCO-397).
        val html = render(
            requirements = mapOf(item("redstone") to 3165, item("oak_planks") to 100),
            containerCounts = mapOf("minecraft:redstone" to 3165),
        )

        assertContains(html, "That is normal for a farm or a sorter")
        assertFalse(html.contains("class=\"callout import-review__warnings\""), "no warning strip for something that is not wrong")
    }

    @Test
    fun `a build with only a few filter items says nothing at all`() {
        // Every sorter has some. Announcing a 2% share would put this line on every import.
        val html = render(
            requirements = mapOf(item("oak_planks") to 1000, item("redstone") to 20),
            containerCounts = mapOf("minecraft:redstone" to 20),
        )

        assertFalse(html.contains("import-review__stocked-lead"), "below the threshold, the lead is silent")
        assertContains(html, "in containers", message = "but the row itself is still marked")
    }

    @Test
    fun `cancel goes back to the roadmap, where the world opens`() {
        val html = render(requirements = mapOf(item("oak_planks") to 100))

        assertContains(html, """href="/worlds/1/roadmap">Cancel""")
    }

    // --- Which door you came in by (MCO-646) ---

    private val designDoor = ImportOrigin.Design(42, "Iron farm")

    private fun cancelHref(html: String): String? =
        Regex("""<a[^>]*href="([^"]+)"[^>]*>Cancel</a>""").find(html)?.groupValues?.get(1)

    @Test
    fun `the design door's Cancel and back arrow go to the design`() {
        val html = render(requirements = mapOf(item("glass") to 1), origin = designDoor)
        assertEquals("/designs/42", cancelHref(html))
        assertContains(html, "href=\"/designs/42\"")
        assertFalse(html.contains("/worlds/1/roadmap\" class=\"btn"), "nothing on the design door goes to the roadmap")
    }

    @Test
    fun `the schematic door's Cancel goes to the roadmap`() {
        assertEquals("/worlds/1/roadmap", cancelHref(render(requirements = mapOf(item("glass") to 1))))
    }

    @Test
    fun `the meta line names the design on one door and the files on the other`() {
        assertContains(render(requirements = mapOf(item("glass") to 1), origin = designDoor), ">Iron farm</a>")
        val schematic = render(
            requirements = mapOf(item("glass") to 1),
            origin = ImportOrigin.Schematic(listOf("witch-hut.litematic", "storage.litematic")),
        )
        assertContains(schematic, "witch-hut.litematic, storage.litematic")
        assertContains(schematic, "into World")
    }

    @Test
    fun `the empty copy names the door`() {
        assertContains(render(requirements = emptyMap(), origin = designDoor), "This design has no materials.")
        val schematic = render(requirements = emptyMap())
        assertContains(schematic, "This schematic contains no recognisable materials.")
        assertFalse(schematic.contains("This design has no materials."))
    }

    @Test
    fun `the lead sits over the materials, not under the h1`() {
        val html = render(requirements = mapOf(item("glass") to 1))
        val lead = html.indexOf("Each material becomes a resource to gather in the project.")
        assertTrue(lead > html.indexOf("import-review__materials"), "inside the materials section")
        assertContains(html, "you can add it back from the project's checklist")
    }

    @Test
    fun `a wizard step keeps Skip and Done, and has no Cancel`() {
        val html = render(
            requirements = mapOf(item("glass") to 1),
            origin = designDoor,
            wizard = ImportWizardStep(position = 1, total = 3, nextHref = "/next", returnHref = "/plan"),
        )
        assertContains(html, "Skip this one")
        assertContains(html, "Done, back to plan")
        assertEquals(null, cancelHref(html))
    }

    @Test
    fun `the review posts with htmx so a validation error stays on the page`() {
        val html = render(requirements = mapOf(item("glass") to 1))
        val form = Regex("""<form[^>]*id="import-review-form"[^>]*>""").find(html)?.value ?: error("no form")
        assertContains(form, "hx-post=\"/worlds/1/projects/from-schematic\"")
        assertContains(form, "action=\"/worlds/1/projects/from-schematic\"", message = "and still submits without scripting")
        assertContains(html, "data-error-for=\"materials\"")
        assertContains(html, "data-error-for=\"name\"")
    }

    // --- What it supplies (MCO-646) ---

    private val oakLog = Item("minecraft:oak_log", "Oak Log")
    private val cherryLog = Item("minecraft:cherry_log", "Cherry Log")

    @Test
    fun `an item two modes make is one row naming both, at the higher rate`() {
        val rows = supplyRows(
            emptyMap(),
            listOf(
                ImportedRuntimeMode("Azalea", 1, mapOf(oakLog to 30_000)),
                ImportedRuntimeMode("Oak", 0, mapOf(oakLog to 48_000)),
                ImportedRuntimeMode("Cherry", 2, mapOf(cherryLog to 71_700)),
            ),
        )
        assertEquals(
            listOf(SupplyRow(cherryLog, listOf("Cherry"), 71_700), SupplyRow(oakLog, listOf("Oak", "Azalea"), 48_000)),
            rows,
        )
    }

    @Test
    fun `a design with one way to run it supplies from its production`() {
        assertEquals(listOf(SupplyRow(oakLog, emptyList(), 620)), supplyRows(mapOf(oakLog to 620), emptyList()))
    }

    @Test
    fun `the supplies table has a Mode column only with several modes`() {
        val modes = listOf(
            ImportedRuntimeMode("Oak", 0, mapOf(oakLog to 48_000)),
            ImportedRuntimeMode("Azalea", 1, mapOf(oakLog to 30_000)),
        )
        val html = render(requirements = mapOf(item("glass") to 1), origin = designDoor, offerAlreadyBuilt = true, runtimeModes = modes)
        assertContains(html, "Supplies once Done")
        assertContains(html, "Supplies once recorded")
        assertContains(html, ">Mode<")
        assertContains(html, "Oak, Azalea")
        assertContains(html, "48,000 / hour")
        assertContains(html, "Once the project is Done, the farm supplies what every mode makes.")

        val single = render(requirements = mapOf(item("glass") to 1), origin = designDoor, offerAlreadyBuilt = true, production = mapOf(oakLog to 620))
        assertFalse(single.contains(">Mode<"))
        assertFalse(single.contains("import-review__makes-nothing"))
    }

    @Test
    fun `a design that makes nothing says what recording it as built does`() {
        val html = render(requirements = mapOf(item("glass") to 1), origin = designDoor, offerAlreadyBuilt = true)
        assertContains(html, "The design lists nothing it makes, so it goes to Done as making nothing.")
        assertFalse(html.contains("Supplies once"))
    }

    @Test
    fun `ticking already built folds the materials to one line`() {
        val html = render(
            requirements = mapOf(item("glass") to 1, item("oak_planks") to 2),
            origin = designDoor,
            offerAlreadyBuilt = true,
        )
        assertContains(html, "Nothing to gather: it's built")
        assertContains(html, "Records it as a finished project that produces from now on, with nothing to gather.")
        assertFalse(html.contains("Use this for a farm"), "the hint is one sentence")
    }

    // --- Quantities (MCO-707 via MCO-646) ---

    @Test
    fun `rows round up to shulker boxes and stacks, and carry the exact count`() {
        val stoneBricks = Item("minecraft:stone_bricks", "Stone Bricks")
        val slab = Item("minecraft:stone_brick_slab", "Stone Brick Slab")
        val bucket = Item("minecraft:water_bucket", "Water Bucket")
        val html = render(
            requirements = mapOf(stoneBricks to 1691, slab to 373, bucket to 1),
            placedCounts = mapOf("minecraft:water_bucket" to 228),
            stackSizes = StackSizes(mapOf(stoneBricks.id to 64, slab.id to 64, bucket.id to 1)),
        )
        assertContains(html, """<span class="quantity__n">1</span><span class="quantity__unit">sb</span>""")
        assertContains(html, """<span class="quantity__n">6</span><span class="quantity__unit">st</span>""")
        assertContains(html, "placed 228×")
        // The payload is the exact count: a rounded figure there would change what is imported.
        assertContains(html, "data-amount=\"1691\"")
        assertContains(html, "minecraft:stone_bricks=1691")
    }

    // --- Warnings (MCO-646) ---

    @Test
    fun `the creative-only strip names each row as name, amount, without an em dash`() {
        val bubble = Item("minecraft:bubble_column", "Bubble Column")
        val html = render(
            requirements = mapOf(bubble to 126),
            warnings = ImportWarnings(listOf(ImportWarning(bubble, 126, ImportWarningKind.UNOBTAINABLE))),
        )
        assertContains(html, "Not obtainable in survival: ")
        assertContains(html, "Bubble Column, 126. Nothing in this Minecraft version produces it, so the plan shows it as blocked.")
        assertContains(html, "class=\"callout__lead\"")
    }

    @Test
    fun `several creative-only rows read as them`() {
        val a = Item("minecraft:bubble_column", "Bubble Column")
        val b = Item("minecraft:barrier", "Barrier")
        assertEquals(
            "Bubble Column, 126; Barrier, 4. Nothing in this Minecraft version produces them, so the plan shows them as blocked.",
            unobtainableLine(listOf(
                ImportWarning(a, 126, ImportWarningKind.UNOBTAINABLE),
                ImportWarning(b, 4, ImportWarningKind.UNOBTAINABLE),
            )),
        )
    }

    @Test
    fun `the count line is singular for one item, and counts a section in while any row is`() {
        assertEquals("1 of 1 item", countLine(1, 1, null))
        assertEquals("1,716 of 2,336 items · 1 of 2 sections", countLine(1716, 2336, 1 to 2))
    }

    @Test
    fun `a section can say it is left out`() {
        val html = render(
            requirements = mapOf(item("glass") to 4000, item("oak_planks") to 700, item("hopper") to 40),
            regions = listOf(frame, shell),
        )
        // Shown by CSS once the section's box is unticked; the counts read items, not blocks.
        assertContains(html, " · left out")
        assertContains(html, "2 materials · 4,200 items")
    }
}
