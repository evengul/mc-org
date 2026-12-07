package app.mcorg.pipeline.idea.createfragments

import app.mcorg.domain.model.minecraft.Litematica
import app.mcorg.domain.model.minecraft.LitematicaRegion
import app.mcorg.pipeline.project.ParsedSchematic
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class LitematicReviewSectionsTest {

    private fun file(name: String, items: Map<String, Int>, vararg regions: LitematicaRegion) =
        ParsedSchematic(
            "$name.litematic",
            Litematica(name, "", "", Triple(1, 1, 1), items, regions.toList()),
        )

    @Test
    fun `each region is a section, named by its file`() {
        val sections = reviewSections(
            listOf(
                file(
                    "farm-overworld", emptyMap(),
                    LitematicaRegion("Collection", mapOf("minecraft:hopper" to 40)),
                    LitematicaRegion("Unnamed", mapOf("minecraft:stone" to 900)),
                ),
                file("farm-nether", emptyMap(), LitematicaRegion("farm-nether", mapOf("minecraft:stone" to 300))),
            )
        )

        assertEquals(
            listOf("farm-overworld", "farm-nether", "farm-overworld · Collection"),
            sections.map { it.name },
            "largest first; a region name that adds nothing is left off",
        )
    }

    @Test
    fun `a file with no regions is one section named after the file`() {
        val sections = reviewSections(
            listOf(
                file("a", mapOf("minecraft:stone" to 5)),
                file("b", mapOf("minecraft:dirt" to 9)),
            )
        )

        assertEquals(listOf(ReviewSection("b", mapOf("minecraft:dirt" to 9)), ReviewSection("a", mapOf("minecraft:stone" to 5))), sections)
    }

    @Test
    fun `fluid cells become one bucket per section`() {
        val sections = reviewSections(
            listOf(
                file("over", emptyMap(), LitematicaRegion("r", mapOf("minecraft:water" to 400, "minecraft:flowing_water" to 30, "minecraft:stone" to 10))),
                file("nether", emptyMap(), LitematicaRegion("r", mapOf("minecraft:water" to 2, "minecraft:lava" to 9))),
            )
        )

        assertEquals(mapOf("minecraft:stone" to 10, "minecraft:water_bucket" to 1), sections.single { it.name == "over" }.items)
        assertEquals(mapOf("minecraft:water_bucket" to 1, "minecraft:lava_bucket" to 1), sections.single { it.name == "nether" }.items)

        val accepted = acceptedReviewItems(
            setOf(0, 1),
            sections.flatMapIndexed { i, s -> s.items.map { (id, n) -> Triple(i, id, n) } },
        )
        assertEquals(2, accepted["minecraft:water_bucket"], "two sections with water ask for two buckets")
    }

    @Test
    fun `accepting sums ticked rows of ticked sections`() {
        val rows = listOf(
            Triple(0, "minecraft:stone", 500),
            Triple(0, "minecraft:glass", 4),
            Triple(1, "minecraft:stone", 200),
            Triple(2, "minecraft:stone", 7000),
        )

        assertEquals(
            mapOf("minecraft:stone" to 700, "minecraft:glass" to 4),
            acceptedReviewItems(setOf(0, 1), rows),
        )
    }

    @Test
    fun `a row of a section that was unticked counts for nothing`() {
        assertEquals(emptyMap(), acceptedReviewItems(emptySet(), listOf(Triple(0, "minecraft:stone", 5))))
    }

    @Test
    fun `section names keep the project review's rule`() {
        assertEquals("f", sectionName("f", "Main", 1))
        assertEquals("f", sectionName("f", " unnamed ", 2))
        assertEquals("f", sectionName("f", "F", 2))
        assertEquals("f · Main", sectionName("f", "Main", 2))
    }

    @Test
    fun `a sum past the form's maximum holds at it instead of wrapping negative`() {
        assertEquals(MAX_ROW_QUANTITY, addQuantities(2_000_000_000, 200_000_000))
        assertEquals(MAX_ROW_QUANTITY, mergeMaterialRows(mapOf("a" to 1_999_999_999), mapOf("a" to 5))["a"])
        assertEquals(MAX_ROW_QUANTITY, acceptedReviewItems(setOf(0, 1), listOf(Triple(0, "a", 2_000_000_000), Triple(1, "a", 2_000_000_000)))["a"])
    }
}
