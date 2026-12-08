package app.mcorg.pipeline.idea.form

import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.idea.SharingNeed
import app.mcorg.domain.idea.creditsFirst
import app.mcorg.domain.idea.firstItemUsedFasterThanMade
import app.mcorg.domain.idea.sharingNeeds
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.Result
import io.ktor.http.Parameters
import io.ktor.http.parametersOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-640 — what the design form needs to save, and what a design needs to be shared.
 *
 * A save needs a name and a category. Everything else may be left unanswered, and unanswered is
 * null: never a default chosen for the author ("All versions", "Mid game", the person saving).
 */
class DesignFormRulesTest {

    private fun params(vararg pairs: Pair<String, String>): Parameters =
        parametersOf(*pairs.map { (k, v) -> k to listOf(v) }.toTypedArray())

    private fun errors(vararg pairs: Pair<String, String>) =
        runBlocking { (ValidateDesignFormStep.process(ValidateDesignFormInput(params(*pairs), "Pebblewick")) as Result.Success).value }

    @Test
    fun `a name and a category are enough to save`() {
        assertEquals(emptyList(), errors("name" to "Iron farm", "category" to "FARM"))
    }

    @Test
    fun `a missing name or category stops the save`() {
        assertEquals(setOf("name", "category"), errors().map { it.parameterName }.toSet())
    }

    @Test
    fun `a blank difficulty saves as none (MCO-447)`() {
        assertEquals(emptyList(), errors("name" to "Iron farm", "category" to "FARM", "difficulty" to ""))
        assertNull(parseDesignForm(params("name" to "Iron farm", "difficulty" to "")).difficulty)
    }

    @Test
    fun `a difficulty that is not one is still refused`() {
        assertEquals(
            listOf("difficulty"),
            errors("name" to "Iron farm", "category" to "FARM", "difficulty" to "VERY_HARD").map { it.parameterName },
        )
    }

    @Test
    fun `no Works in answer is no range, not All versions`() {
        assertNull(parseDesignForm(params("name" to "Iron farm")).versions)
        assertNull(parseDesignForm(params("worksIn" to "")).versions)
        assertEquals(emptyList(), errors("name" to "Iron farm", "category" to "FARM", "worksIn" to ""))
    }

    @Test
    fun `All versions is kept when it is chosen`() {
        assertEquals(DesignVersions.All, parseDesignForm(params("worksIn" to "all")).versions)
    }

    private fun v(s: String) = MinecraftVersion.fromString(s)

    /** MCO-454, board VA2: two ranges, one with changes, below Seam's data, and the note. */
    @Test
    fun `Some versions parses each row, its qualifier and the note`() {
        val versions = parseDesignForm(
            params(
                "worksIn" to "some",
                "versionRange[0][from]" to "1.21.0",
                "versionRange[0][to]" to "",
                "versionRange[0][changes]" to "published",
                "versionRange[3][from]" to "1.13.0",
                "versionRange[3][to]" to "1.20.6",
                "versionRange[3][changes]" to "changes",
                "versionNote" to "  Before 1.21 there is no crafter.  ",
            )
        ).versions
        assertEquals(
            DesignVersions.Some(
                listOf(VersionSpan(v("1.21"), null), VersionSpan(v("1.13"), v("1.20.6"), withChanges = true)),
                note = "Before 1.21 there is no crafter.",
            ),
            versions,
        )
    }

    @Test
    fun `Some versions with no row that names a version is no answer`() {
        assertNull(parseDesignForm(params("worksIn" to "some", "versionRange[0][from]" to "", "versionRange[0][to]" to "")).versions)
    }

    @Test
    fun `the rows are ignored while All versions is pressed`() {
        assertEquals(DesignVersions.All, parseDesignForm(params("worksIn" to "all", "versionRange[0][from]" to "1.21.0")).versions)
    }

    @Test
    fun `a range that ends before it starts, or a version that isn't one, is refused and never widened`() {
        val backwards = errors(
            "name" to "Iron farm", "category" to "FARM", "worksIn" to "some",
            "versionRange[0][from]" to "1.21.0", "versionRange[0][to]" to "1.20.0",
        )
        assertEquals(listOf("versionRange[0][to]"), backwards.map { it.parameterName })

        val notAVersion = params("worksIn" to "some", "versionRange[0][from]" to "nope")
        assertEquals(listOf("versionRange[0][from]"), runBlocking {
            (ValidateDesignFormStep.process(ValidateDesignFormInput(notAVersion, "x")) as Result.Success).value
        }.filter { it.parameterName.startsWith("versionRange") }.map { it.parameterName })
        assertNull(parseDesignForm(notAVersion).versions, "never All versions")
    }

    /** Overlap and a missing note save: sharing asks for them (MCO-454). */
    @Test
    fun `overlapping ranges save`() {
        assertEquals(
            emptyList(),
            errors(
                "name" to "Iron farm", "category" to "FARM", "worksIn" to "some",
                "versionRange[0][from]" to "1.17.0", "versionRange[0][to]" to "1.21.4",
                "versionRange[1][from]" to "1.21.3", "versionRange[1][to]" to "",
                "versionRange[1][changes]" to "changes",
            ),
        )
    }

    @Test
    fun `item checks are scoped to the widest range Works in claims`() {
        val scoped = params(
            "worksIn" to "some",
            "versionRange[0][from]" to "1.21.0", "versionRange[0][to]" to "",
            "versionRange[1][from]" to "1.13.0", "versionRange[1][to]" to "1.20.6",
        ).scopedToWorksIn()
        assertEquals("lowerBounded", scoped["versionRangeType"])
        assertEquals("1.13.0", scoped["versionFrom"])
        assertEquals("unbounded", params("name" to "x").scopedToWorksIn()["versionRangeType"])
    }

    /** Review finding: no ingested version lies in 1.13 to 1.17, so scoping to it found no item at all. */
    @Test
    fun `a range wholly before the ingested versions checks items against every version, not none`() {
        val older = params("worksIn" to "some", "versionRange[0][from]" to "1.13.0", "versionRange[0][to]" to "1.17.0")
        assertEquals("unbounded", older.scopedToWorksIn()["versionRangeType"])
        assertEquals(MinecraftVersionRange.Unbounded, parseDesignForm(older).versionRange)
        val reaching = params("worksIn" to "some", "versionRange[0][from]" to "1.13.0", "versionRange[0][to]" to "1.18.2")
        assertEquals("bounded", reaching.scopedToWorksIn()["versionRangeType"])
    }

    /** MCO-484, board D1. */
    @Test
    fun `the duping boxes are read, and unticked is it doesn't dupe`() {
        val both = parseDesignForm(params("dupesTnt" to "on", "dupesBlocks" to "on"))
        assertTrue(both.dupesTnt && both.dupesBlocks)
        val none = parseDesignForm(params("name" to "x"))
        assertTrue(!none.dupesTnt && !none.dupesBlocks)
    }

    @Test
    fun `an unanswered Who made it saves with no credit`() {
        assertNull(parseDesignForm(params("name" to "Iron farm"), selfName = "Pebblewick").author)
        assertEquals(emptyList(), errors("name" to "Iron farm", "category" to "FARM"))
    }

    @Test
    fun `Someone else with no name is refused, not saved as no credit`() {
        assertEquals(
            listOf("creditNames"),
            errors("name" to "Iron farm", "category" to "FARM", "credit" to "other", "creditNames" to " ").map { it.parameterName },
        )
    }

    @Test
    fun `an unknown category is left out rather than failing the parse`() {
        assertNull(parseDesignForm(params("category" to "NOT_A_CATEGORY")).category)
    }

    @Test
    fun `toCreateInput carries unanswered fields as null`() {
        val input = DesignFormData(name = "Iron farm", category = IdeaCategory.FARM).toCreateInput()
        assertNull(input.difficulty)
        assertNull(input.author)
        assertNull(input.versions)
        assertEquals("", input.description)
    }

    @Test
    fun `materials count from the base list or a build-time variant's own`() {
        assertTrue(!DesignFormData().hasMaterials)
        assertTrue(DesignFormData(itemRequirements = mapOf("minecraft:stone" to 64)).hasMaterials)
        assertTrue(
            DesignFormData(
                productionModes = listOf(
                    DesignFormProductionMode(kind = IdeaModeKind.BUILD_TIME, requirements = mapOf("minecraft:stone" to 64)),
                ),
            ).hasMaterials
        )
        // A runtime mode does not change what the build costs, so it carries no list.
        assertTrue(
            !DesignFormData(
                productionModes = listOf(DesignFormProductionMode(rates = mapOf("minecraft:cobblestone" to 1200))),
            ).hasMaterials
        )
    }

    @Test
    fun `sharing needs a material list, a chosen range and an answer to Who made it`() {
        assertEquals(
            listOf(SharingNeed.MATERIALS, SharingNeed.VERSION_RANGE, SharingNeed.CREDIT),
            sharingNeeds(hasMaterials = false, versions = null, hasCredit = false, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false),
        )
        assertEquals(emptyList(), sharingNeeds(hasMaterials = true, versions = DesignVersions.All, hasCredit = true, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false))
    }

    @Test
    fun `sharing needs a source unless it is credited I did (MCO-455)`() {
        assertEquals(
            listOf(SharingNeed.SOURCE),
            sharingNeeds(hasMaterials = true, versions = DesignVersions.All, hasCredit = true, hasSource = false, creditedToCreator = false, usesMoreThanItMakes = false, unnamedWays = false),
        )
        assertEquals(
            emptyList(),
            sharingNeeds(hasMaterials = true, versions = DesignVersions.All, hasCredit = true, hasSource = false, creditedToCreator = true, usesMoreThanItMakes = false, unnamedWays = false),
        )
    }

    @Test
    fun `I did is the creator's name first on the credit, and never an unknown or missing one (MCO-455)`() {
        assertTrue(Author.SingleAuthor("mcname").creditsFirst("mcname"))
        assertTrue(
            Author.Team(listOf(Author.TeamAuthor("Other", 1, "", emptyList()), Author.TeamAuthor("mcname", 0, "", emptyList())))
                .creditsFirst("mcname")
        )
        assertFalse(Author.SingleAuthor("Mossbottom").creditsFirst("mcname"))
        assertFalse(Author.Unknown.creditsFirst("mcname"))
        assertFalse((null as Author?).creditsFirst("mcname"))
        assertFalse(Author.SingleAuthor("mcname").creditsFirst(null))
    }

    @Test
    fun `the form parses what each mode uses, a blank rate as not measured (MCO-452)`() {
        val data = parseDesignForm(
            params(
                "productionMode[0][name]" to "",
                "productionRate[0][minecraft:carrot]" to "45910",
                "productionUse[0][minecraft:bone_meal]" to "",
                "productionMode[1][name]" to "Idle",
                "productionUse[1][minecraft:bone_meal]" to "10",
                "productionUse[1][minecraft:water_bucket]" to "-3",
            )
        )
        val modes = data.productionModes.orEmpty()
        assertEquals(mapOf("minecraft:bone_meal" to null), modes[0].uses)
        assertEquals(mapOf("minecraft:carrot" to 45910), modes[0].rates)
        // A mode that only says what it uses survives the form; a malformed rate drops its row.
        assertEquals(mapOf("minecraft:bone_meal" to 10), modes[1].uses)
    }

    @Test
    fun `a farm that uses what it does not make, like the Nano Crop Farm's bone meal, can be shared (MCO-452)`() {
        val nanoCrop = DesignFormData(
            productionModes = listOf(
                DesignFormProductionMode(
                    rates = mapOf("minecraft:carrot" to 45910, "minecraft:wheat" to 16000),
                    uses = mapOf("minecraft:bone_meal" to null),
                )
            ),
        )
        assertNull(nanoCrop.itemUsedFasterThanMade)
    }

    @Test
    fun `using more of an item than the same mode makes is the one rates case sharing refuses (MCO-452)`() {
        val modes = listOf(
            DesignFormProductionMode(name = "Oak", rates = mapOf("minecraft:bone_meal" to 100), uses = mapOf("minecraft:bone_meal" to 2400)),
        )
        assertEquals("minecraft:bone_meal", DesignFormData(productionModes = modes).itemUsedFasterThanMade)
        assertEquals(
            listOf(SharingNeed.RATES),
            sharingNeeds(hasMaterials = true, versions = DesignVersions.All, hasCredit = true, hasSource = true, creditedToCreator = false, usesMoreThanItMakes = true, unnamedWays = false),
        )
    }

    @Test
    fun `uses and makes are compared within one mode, and an unmeasured rate is no evidence (MCO-452)`() {
        // Cherry uses bone meal fast, but only Birch makes it: two modes, no contradiction.
        assertNull(
            firstItemUsedFasterThanMade(
                listOf(
                    mapOf<String, Int?>() to mapOf("minecraft:bone_meal" to 2400),
                    mapOf<String, Int?>("minecraft:bone_meal" to 100) to mapOf(),
                )
            )
        )
        assertNull(firstItemUsedFasterThanMade(listOf(mapOf<String, Int?>("minecraft:bone_meal" to null) to mapOf("minecraft:bone_meal" to 2400))))
        assertNull(firstItemUsedFasterThanMade(listOf(mapOf<String, Int?>("minecraft:bone_meal" to 2400) to mapOf("minecraft:bone_meal" to null))))
        // Equal is a farm that breaks even, not one that empties itself.
        assertNull(firstItemUsedFasterThanMade(listOf(mapOf<String, Int?>("minecraft:bone_meal" to 2400) to mapOf("minecraft:bone_meal" to 2400))))
    }

    @Test
    fun `an unknown author is an answer, so it is credit enough to share (MCO-453)`() {
        val data = parseDesignForm(params("credit" to "unknown"))
        assertEquals(Author.Unknown, data.author)
    }

    @Test
    fun `typed map category fields keep each filled row and drop the blank one`() {
        // Ported from the drafts' save test: the round trip it covered still matters, the route
        // it used does not.
        val data = parseDesignForm(
            Parameters.build {
                append("category", "TNT")
                append("categoryData.specs.key[]", "TNT per piston")
                append("categoryData.specs.value[]", "10")
                append("categoryData.specs.key[]", "Remaining fuse")
                append("categoryData.specs.value[]", "21gt")
                // The form always carries a trailing blank row — it must not become an entry.
                append("categoryData.specs.key[]", "")
                append("categoryData.specs.value[]", "")
            }
        )

        val specs = data.categoryData?.get("specs") as? CategoryValue.MapValue
        assertEquals(
            mapOf("TNT per piston" to CategoryValue.TextValue("10"), "Remaining fuse" to CategoryValue.TextValue("21gt")),
            specs?.value,
        )
    }

    @Test
    fun `name and description are stored trimmed, as they are validated`() {
        val data = parseDesignForm(params("name" to "  Iron farm ", "description" to " Golems \n"))
        assertEquals("Iron farm", data.name)
        assertEquals("Golems", data.description)
    }

    @Test
    fun `a full form parses into every field`() {
        val data = parseDesignForm(
            params(
                "name" to "Iron farm",
                "description" to "Villagers and golems",
                "difficulty" to "MID_GAME",
                "category" to "FARM",
                "credit" to "other",
                "creditNames" to "Mossbottom",
                "worksIn" to "all",
                "itemRequirements[minecraft:bed]" to "3",
            )
        )
        assertEquals("Iron farm", data.name)
        assertEquals(IdeaDifficulty.MID_GAME, data.difficulty)
        assertEquals(IdeaCategory.FARM, data.category)
        assertEquals(Author.SingleAuthor("Mossbottom"), data.author)
        assertEquals(DesignVersions.All, data.versions)
        assertEquals(mapOf("minecraft:bed" to 3), data.itemRequirements)
    }
}
