package app.mcorg.pipeline.idea.source

import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.DesignCredit
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.minecraft.MinecraftVersion.Release
import app.mcorg.pipeline.idea.form.DesignFormData
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-845: RedenMC's answers, as captured from its API on 2026-12-13, read into what the design
 * form fills in. The fixtures are real responses, so a field the API renames shows up here.
 */
class RedenMcTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun fixture(name: String): RedenMcList =
        json.decodeFromString(RedenMcList.serializer(), javaClass.getResource("/redenmc/$name")!!.readText())

    private val known = listOf(
        Release(1, 17, 1), Release(1, 18, 2), Release(1, 19, 3), Release(1, 19, 4), Release(1, 20, 4), Release(1, 20, 6),
        Release(1, 21, 4), Release(1, 21, 11), Release(26, 1, 0),
    )

    // --- Credit -------------------------------------------------------------------------------

    @Test
    fun `an original design is credited to its uploader, with no upload credit`() {
        val design = fixture("info-original.json").d.single().toSourceDesign(known)
        assertEquals(Author.SingleAuthor("pikuto"), design.author)
        assertEquals(emptyList(), design.credits)
        assertEquals("1.17~1.21.4 AMATERAS Iron farm V2C", design.name)
        assertEquals(IdeaCategory.FARM, design.category)
        assertEquals("https://redenmc.com/litematica/30f14d8b-fc42-447c-86f7-d852db330cff", design.pageUrl)
        assertEquals("https://static.redenmc.com/hashed/91be8ff174553905ab984b70070b152c.png", design.previewImageUrl)
    }

    @Test
    fun `a design that is not original is credited to the designer its description names, and its uploader gets a credit`() {
        // "## Designer" / "- @Hydrogen_PDC"
        val heading = fixture("info-not-original-heading.json").d.single().toSourceDesign(known)
        assertEquals(Author.SingleAuthor("Hydrogen_PDC"), heading.author)
        assertEquals(listOf(DesignCredit("Uploaded to RedenMC", listOf("Scorpio"))), heading.credits)
        assertEquals(listOf("https://youtu.be/2Z-ijCl_BNY?si=B872DO4BuhtzAnmv"), heading.references)

        // "Designer" / "" / "@Hydrogen_PDC", as a minemev-sourced design writes it.
        val plain = fixture("info-not-original-plain.json").d.single().toSourceDesign(known)
        assertEquals(Author.SingleAuthor("Hydrogen_PDC"), plain.author)
        assertEquals(listOf(DesignCredit("Uploaded to RedenMC", listOf("TMC_Catalogue"))), plain.credits)
    }

    @Test
    fun `a design that is not original and names nobody has an unknown designer`() {
        val design = RedenMcDesign(key = "k", name = "Farm", author = RedenMcAuthor("Uploader"), original = false, description = "Just a farm.")
            .toSourceDesign(known)
        assertEquals(Author.Unknown, design.author)
        assertEquals(listOf(DesignCredit("Uploaded to RedenMC", listOf("Uploader"))), design.credits)
    }

    @Test
    fun `a missing original flag is never read as original`() {
        // Search hits leave the flag out where the design's details say false.
        val design = RedenMcDesign(key = "k", name = "Farm", author = RedenMcAuthor("Uploader"), original = null).toSourceDesign(known)
        assertEquals(Author.Unknown, design.author)
        assertEquals("Uploader", design.credits.single().names.single())
    }

    @Test
    fun `the designer line keeps names and drops notes in brackets`() {
        assertEquals(listOf("disharmonica_"), namedDesigners("## Designer\n- @disharmonica_ (aka @Hexatron)\n## Credits\n- @slick"))
        assertEquals(listOf("Ilmango", "Gnembon"), namedDesigners("Designers: @Ilmango, @Gnembon"))
        assertEquals(listOf("A_b"), namedDesigners("**Designed by:** @A_b"))
        assertEquals(emptyList(), namedDesigners("## Designer\n"))
        // A line that names nobody does not end the search.
        assertEquals(listOf("X_y"), namedDesigners("Designer: see the credits below\n## Designer\n- @X_y"))
        assertEquals(emptyList(), namedDesigners("The designer was clever."))
        assertEquals(emptyList(), namedDesigners(null))
    }

    // --- Versions -----------------------------------------------------------------------------

    @Test
    fun `listed series up to the newest Seam knows run to the latest`() {
        val versions = designVersionsOf(listOf("1.17.x", "1.18.x", "1.19.x", "1.20.x", "1.21.x", "26.x"), known)
        assertEquals(DesignVersions.Some(listOf(VersionSpan(from = Release(1, 17, 1), to = null))), versions)
    }

    @Test
    fun `listed versions that stop short end at the newest Seam knows in that series`() {
        val versions = designVersionsOf(listOf("1.19.3", "1.19.4", "1.20.x"), known)
        assertEquals(DesignVersions.Some(listOf(VersionSpan(from = Release(1, 19, 3), to = Release(1, 20, 6)))), versions)
    }

    @Test
    fun `no versions, or one Seam can't read, leaves Works in unanswered`() {
        assertNull(designVersionsOf(emptyList(), known))
        assertNull(designVersionsOf(listOf("1.20.x", "latest"), known))
    }

    // --- Links and images ---------------------------------------------------------------------

    @Test
    fun `a RedenMC design link gives its key, and nothing else does`() {
        assertEquals("supremeraid", RedenMc.keyOf("https://redenmc.com/litematica/supremeraid"))
        assertEquals("30f14d8b-fc42-447c-86f7-d852db330cff", RedenMc.keyOf("https://www.redenmc.com/litematica/30f14d8b-fc42-447c-86f7-d852db330cff?tab=files#x"))
        assertEquals("supremeraid", RedenMc.keyOf("https://redenmc.com/en/litematica/supremeraid"))
        assertNull(RedenMc.keyOf("https://redenmc.com/litematica"))
        assertNull(RedenMc.keyOf("https://redenmc.com/litematica/earning"))
        assertNull(RedenMc.keyOf("https://redenmc.com/litematica/a/b"))
        assertNull(RedenMc.keyOf("https://redenmc.com.evil.example/litematica/x"))
        assertNull(RedenMc.keyOf("https://discord.com/channels/1/2/3"))
        assertNull(RedenMc.keyOf("javascript:alert(1)"))
        assertNull(RedenMc.keyOf("https://redenmc.com/litematica/..%2F..%2Fapi"))
    }

    @Test
    fun `only RedenMC's preview images are copied, never its files`() {
        assertTrue(RedenMc.isPreviewImage("https://static.redenmc.com/hashed/91be8ff174553905ab984b70070b152c.png"))
        assertTrue(RedenMc.isPreviewImage("https://static.redenmc.com/hashed/ab1193ed4dae8bae3409620ce2b83ad5.jpg"))
        // A design's .litematic lives on the same host, under another path.
        assertFalse(RedenMc.isPreviewImage("https://static.redenmc.com/minemev/30f14d8b-fc42-447c-86f7-d852db330cff/farm.litematic"))
        assertFalse(RedenMc.isPreviewImage("https://static.redenmc.com/hashed/91be8ff174553905ab984b70070b152c.litematic"))
        assertFalse(RedenMc.isPreviewImage("http://static.redenmc.com/hashed/91be8ff174553905ab984b70070b152c.png"))
        assertFalse(RedenMc.isPreviewImage("https://evil.example/hashed/91be8ff174553905ab984b70070b152c.png"))
        assertFalse(RedenMc.isPreviewImage("https://static.redenmc.com/hashed/91be8ff174553905ab984b70070b152c.png?x=1"))
        assertFalse(RedenMc.isPreviewImage("https://static.redenmc.com/hashed/../minemev/91be8ff174553905ab984b70070b152c.png"))
    }

    @Test
    fun `a search hit lists text only`() {
        val hits = fixture("search-iron-farm.json").d.map { it.toHit() }
        assertEquals(5, hits.size)
        assertEquals("Scorpio", hits.first().uploader)
        assertEquals(listOf("1.17.x", "1.18.x", "1.19.x", "1.20.x", "1.21.x", "26.x"), hits.first().versions)
    }

    // --- Filling the form ---------------------------------------------------------------------

    private val picked = fixture("info-not-original-heading.json").d.single().toSourceDesign(known)

    @Test
    fun `a new design takes everything the source says, and keeps materials and its other answers`() {
        val form = DesignFormData(
            name = "Typed first",
            itemRequirements = mapOf("minecraft:hopper" to 4),
            credits = listOf(DesignCredit("Uploaded to RedenMC", listOf("SomeoneEarlier")), DesignCredit("Tester", listOf("Me"))),
            dupesTnt = true,
        )
        val filled = form.filledFrom(picked, onlyBlanks = false)
        assertEquals("4.48M Supreme Raid Farm", filled.name)
        assertEquals(Author.SingleAuthor("Hydrogen_PDC"), filled.author)
        assertEquals(IdeaCategory.FARM, filled.category)
        assertEquals(mapOf("minecraft:hopper" to 4), filled.itemRequirements)
        assertTrue(filled.dupesTnt)
        // A second pick replaces the first uploader's credit and keeps the author's own.
        assertEquals(listOf(DesignCredit("Tester", listOf("Me")), DesignCredit("Uploaded to RedenMC", listOf("Scorpio"))), filled.credits)
        assertEquals(
            CategoryValue.MultiSelectValue(setOf("https://youtu.be/2Z-ijCl_BNY?si=B872DO4BuhtzAnmv")),
            filled.categoryData?.get("references"),
        )
    }

    @Test
    fun `an existing design only has its empty fields filled`() {
        val form = DesignFormData(
            name = "My own name",
            description = "",
            author = Author.Unknown,
            category = IdeaCategory.OTHER,
            versions = DesignVersions.All,
        )
        val filled = form.filledFrom(picked, onlyBlanks = true)
        assertEquals("My own name", filled.name)
        assertEquals(Author.Unknown, filled.author)
        assertEquals(IdeaCategory.OTHER, filled.category)
        assertEquals(DesignVersions.All, filled.versions)
        // Blank text is unanswered.
        assertEquals(picked.description, filled.description)
        assertEquals(picked.credits, filled.credits)
    }

    @Test
    fun `a reference link waits for a category, since the form has nowhere to show it without one`() {
        val noCategory = picked.copy(category = null)
        assertNull(DesignFormData().filledFrom(noCategory, onlyBlanks = false).categoryData)
    }
}
