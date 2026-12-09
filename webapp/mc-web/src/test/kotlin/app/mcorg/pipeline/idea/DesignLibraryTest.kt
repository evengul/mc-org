package app.mcorg.pipeline.idea

import app.mcorg.item.Experience
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import io.ktor.http.parametersOf
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DesignLibraryTest {

    private val me = 1
    private val them = 2

    private fun design(
        id: Int,
        name: String,
        createdBy: Int = me,
        visibility: IdeaVisibility = IdeaVisibility.PRIVATE,
        category: IdeaCategory = IdeaCategory.FARM,
        outputs: List<DesignOutput> = emptyList(),
        modeCount: Int = outputs.map { it.modeId }.distinct().size,
        sharedWith: List<String> = emptyList(),
        dupesTnt: Boolean = false,
        dupesBlocks: Boolean = false,
    ) = DesignSummary(
        id = id,
        name = name,
        category = category,
        author = Author.Unknown,
        versions = DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(MinecraftVersion.Release(minor = 21, patch = 0))),
        visibility = visibility,
        sharedWith = sharedWith,
        createdBy = createdBy,
        createdAt = ZonedDateTime.now(),
        modeCount = modeCount,
        outputs = outputs,
        materialCount = 0,
        itemCount = 0,
        dupesTnt = dupesTnt,
        dupesBlocks = dupesBlocks,
    )

    private fun out(item: String, name: String, rate: Int?, mode: Int = 1) =
        DesignOutput(modeId = mode, itemId = "minecraft:$item", name = name, ratePerHour = rate)

    // --- Shelves ---

    /** MCO-774: someone else's private design reaches the library only through a world share. */
    @Test
    fun `a private design someone else shared with your world sits on its own shelf, not the community's`() {
        val library = listOf(
            design(1, "My shared with Survival", createdBy = me, sharedWith = listOf("Survival")),
            design(2, "Their world share", createdBy = them, sharedWith = listOf("Survival")),
            design(3, "Their public", createdBy = them, visibility = IdeaVisibility.PUBLIC, sharedWith = listOf("Survival")),
        )

        val view = assertIs<DesignLibraryView.Shelves>(DesignLibrary.view(library, DesignFilters(), viewerId = me))

        assertEquals(listOf("My shared with Survival"), view.yours.map { it.name })
        assertEquals(listOf("Their world share"), view.worlds.map { it.name })
        assertEquals(listOf("Their public"), view.community.map { it.name })
    }

    @Test
    fun `yours holds everything you made, the community shelf only what others shared`() {
        val library = listOf(
            design(1, "My private", createdBy = me),
            design(2, "My shared", createdBy = me, visibility = IdeaVisibility.PUBLIC),
            design(3, "Their shared", createdBy = them, visibility = IdeaVisibility.PUBLIC),
        )

        val view = assertIs<DesignLibraryView.Shelves>(DesignLibrary.view(library, DesignFilters(), viewerId = me))

        assertEquals(listOf("My private", "My shared"), view.yours.map { it.name })
        assertEquals(listOf("Their shared"), view.community.map { it.name })
    }

    @Test
    fun `with no viewer there is no shelf of yours`() {
        val library = listOf(design(1, "Shared", createdBy = me, visibility = IdeaVisibility.PUBLIC))

        val view = assertIs<DesignLibraryView.Shelves>(DesignLibrary.view(library, DesignFilters(), viewerId = null))

        assertEquals(emptyList(), view.yours)
        assertEquals(listOf("Shared"), view.community.map { it.name })
    }

    @Test
    fun `category narrows the shelves, and the counts stay the whole library's, most first`() {
        val library = listOf(
            design(1, "Farm A"),
            design(2, "Farm B"),
            design(3, "Hall", category = IdeaCategory.STORAGE),
        )

        val view = DesignLibrary.view(library, DesignFilters(category = IdeaCategory.STORAGE), viewerId = me)

        assertIs<DesignLibraryView.Shelves>(view)
        assertEquals(listOf("Hall"), view.yours.map { it.name })
        assertEquals(3, view.total)
        assertEquals(listOf(CategoryCount(IdeaCategory.FARM, 2), CategoryCount(IdeaCategory.STORAGE, 1)), view.categories)
    }

    // --- Search ---

    @Test
    fun `an item search ranks the designs that make it by rate, and name matches follow`() {
        val library = listOf(
            design(1, "Slime Ball Sorter Hall", category = IdeaCategory.STORAGE),
            design(2, "Swamp Slime Farm", outputs = listOf(out("slime_ball", "Slime Ball (Item)", 9_400))),
            design(3, "Oozing Slime Farm", outputs = listOf(out("slime_ball", "Slime Ball (Item)", 128_000))),
            design(4, "Iron Farm", outputs = listOf(out("iron_ingot", "Iron Ingot", 3_800))),
        )

        val view = assertIs<DesignLibraryView.Search>(DesignLibrary.view(library, DesignFilters(query = "slime ball"), me))

        assertEquals(listOf("Oozing Slime Farm", "Swamp Slime Farm", "Slime Ball Sorter Hall"), view.matches.map { it.design.name })
        assertEquals(listOf(128_000, 9_400, null), view.matches.map { it.madeItem?.ratePerHour })
        assertEquals(2, view.makeCount)
        assertEquals("Slime Ball", view.itemName)
    }

    @Test
    fun `a design found by its output reports its best matching output, unmeasured last`() {
        val library = listOf(
            design(1, "Piglin Bartering Farm", outputs = listOf(
                out("gravel", "Gravel (Block)", null, mode = 1),
                out("gravel", "Gravel (Block)", 82_901, mode = 2),
                out("blackstone", "Blackstone", 82_712, mode = 2),
            )),
        )

        val view = assertIs<DesignLibraryView.Search>(DesignLibrary.view(library, DesignFilters(query = "Gravel"), me))

        assertEquals(82_901, view.matches.single().madeItem?.ratePerHour)
    }

    @Test
    fun `when the makers make different matching items, no one item is named`() {
        val library = listOf(
            design(1, "Ice Farm", outputs = listOf(out("ice", "Ice", 72_000))),
            design(2, "Packer", outputs = listOf(out("packed_ice", "Packed Ice", 8_000))),
        )

        val view = assertIs<DesignLibraryView.Search>(DesignLibrary.view(library, DesignFilters(query = "ice"), me))

        assertEquals(2, view.makeCount)
        assertNull(view.itemName)
    }

    @Test
    fun `search reads the item's name, not its kind suffix`() {
        val library = listOf(design(1, "Sand Duper", outputs = listOf(out("sand", "Sand (Block)", 45_000))))

        val view = assertIs<DesignLibraryView.Search>(DesignLibrary.view(library, DesignFilters(query = "block"), me))

        assertEquals(emptyList(), view.matches)
    }

    // --- The Makes line ---

    @Test
    fun `a design that makes nothing has no Makes line`() {
        assertNull(design(1, "38kGhastFarmRoof").makesLine())
    }

    @Test
    fun `one mode names its top two outputs by rate, then how many more`() {
        val line = design(1, "Piglin", outputs = listOf(
            out("spectral_arrow", "Spectral Arrow", 53_284),
            out("gravel", "Gravel", 82_901),
            out("quartz", "Quartz", null),
            out("blackstone", "Blackstone", 82_712),
        )).makesLine()

        val items = assertIs<MakesLine.Items>(line)
        assertEquals(listOf("Gravel", "Blackstone"), items.shown.map { it.name })
        assertEquals(2, items.more)
    }

    @Test
    fun `several modes making different things read as a range over each mode's main output`() {
        val line = design(1, "7 Type Tree Farm", outputs = listOf(
            out("oak_log", "Oak Log", 48_000, mode = 1),
            out("spruce_log", "Spruce Log", 37_600, mode = 2),
            out("cherry_log", "Cherry Log", 71_700, mode = 3),
            out("stick", "Stick", 900, mode = 3),
        )).makesLine()

        assertEquals(MakesLine.Modes(noun = "logs", item = null, minRate = 37_600, maxRate = 71_700, modeCount = 3), line)
    }

    @Test
    fun `several modes making the same item name the item`() {
        val line = design(1, "Ice Farm", outputs = listOf(
            out("ice", "Ice", 72_000, mode = 1),
            out("ice", "Ice", 36_000, mode = 2),
        )).makesLine()

        val modes = assertIs<MakesLine.Modes>(line)
        assertEquals("minecraft:ice", modes.item?.itemId)
        assertEquals(36_000 to 72_000, modes.minRate to modes.maxRate)
    }

    @Test
    fun `items with nothing in common are items, never a guessed category`() {
        assertEquals("logs", collectiveNoun(listOf("Oak Log", "Birch Log")))
        assertEquals("items", collectiveNoun(listOf("Bone", "Arrow")))
        assertEquals("arrows", collectiveNoun(listOf("Arrows", "Spectral Arrows")))
    }

    // --- The URL ---

    @Test
    fun `filters read from the URL, and anything they don't know is ignored`() {
        val filters = DesignFilters.parse(
            parametersOf(
                "query" to listOf("  Gravel "),
                "category" to listOf("farm"),
                "shelf" to listOf("yours"),
                "credit" to listOf("unknown"),
                "difficulty[]" to listOf("EARLY_GAME"),
            )
        )

        assertEquals(DesignFilters("Gravel", IdeaCategory.FARM, Shelf.YOURS, unknownAuthorOnly = true), filters)
        assertEquals(DesignFilters(), DesignFilters.parse(parametersOf("query" to listOf(" "), "category" to listOf("NOPE"))))
    }

    // --- Duping (MCO-484, D3) ---

    private val dupers = listOf(
        design(1, "Ice farm", dupesTnt = true),
        design(2, "Sand duper", dupesTnt = true, dupesBlocks = true),
        design(3, "Carpet duper", dupesBlocks = true),
        design(4, "Crop farm"),
    )

    @Test
    fun `no block duping keeps TNT dupers and leaves block dupers out`() {
        val view = assertIs<DesignLibraryView.Shelves>(
            DesignLibrary.view(dupers, DesignFilters(duping = DupingFilter.NO_BLOCK_DUPING), viewerId = me)
        )
        assertEquals(listOf("Ice farm", "Crop farm"), view.yours.map { it.name })
    }

    @Test
    fun `no duping leaves every duper out, under a search too`() {
        val view = assertIs<DesignLibraryView.Search>(
            DesignLibrary.view(dupers, DesignFilters(query = "farm", duping = DupingFilter.NO_DUPING), viewerId = me)
        )
        assertEquals(listOf("Crop farm"), view.matches.map { it.design.name })
    }

    @Test
    fun `the duping counts are the whole library's, whatever is picked`() {
        val view = DesignLibrary.view(dupers, DesignFilters(duping = DupingFilter.NO_DUPING), viewerId = me)
        assertEquals(
            listOf(
                DupingCount(DupingFilter.ANY, 4),
                DupingCount(DupingFilter.NO_BLOCK_DUPING, 2),
                DupingCount(DupingFilter.NO_DUPING, 1),
            ),
            view.duping,
        )
    }

    @Test
    fun `duping is kept in the URL, and Any is the default`() {
        assertEquals(DupingFilter.NO_BLOCK_DUPING, DesignFilters.parse(parametersOf("duping" to listOf("no-block-duping"))).duping)
        assertEquals(DupingFilter.NO_DUPING, DesignFilters.parse(parametersOf("duping" to listOf("none"))).duping)
        assertEquals(DupingFilter.ANY, DesignFilters.parse(parametersOf("duping" to listOf(""))).duping)
        assertEquals(DupingFilter.ANY, DesignFilters.parse(parametersOf("duping" to listOf("nope"))).duping)
    }

    // --- Experience (MCO-834) ---

    @Test
    fun `browsing by experience, or by xp, finds the farms that make it`() {
        // "xp" needs no alias: it is inside the word.
        val guardian = design(1, "100k Guardian XP Farm", outputs = listOf(
            out("cod", "Cod (Item)", 2_000),
            DesignOutput(modeId = 1, itemId = Experience.ID, name = Experience.NAME, ratePerHour = 100_000),
        ))
        val library = listOf(guardian, design(2, "Experience Bottle Storage", category = IdeaCategory.STORAGE))

        listOf("experience", "xp").forEach { query ->
            val view = assertIs<DesignLibraryView.Search>(DesignLibrary.view(library, DesignFilters(query = query), me))
            assertEquals("100k Guardian XP Farm", view.matches.first().design.name, query)
            assertEquals(Experience.ID, view.matches.first().madeItem?.itemId, query)
        }
    }
}
