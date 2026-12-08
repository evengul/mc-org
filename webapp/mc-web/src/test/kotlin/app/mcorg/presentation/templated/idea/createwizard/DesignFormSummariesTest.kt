package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.DesignFormProductionMode
import app.mcorg.pipeline.idea.images.DesignImage
import org.junit.jupiter.api.Test
import app.mcorg.storage.FileKind
import app.mcorg.storage.FileStatus
import app.mcorg.storage.StoredFile
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** MCO-645 — what the design form's collapsed sections, its Save hint and its refusals say (boards F1–F7). */
class DesignFormSummariesTest {

    @Test
    fun `What it makes says nothing is listed, or leads with the fastest output`() {
        assertEquals("Nothing listed", whatItMakesSummary(emptyList(), emptyMap()))
        assertEquals(
            "Ice 72,000 / hour",
            whatItMakesSummary(listOf(DesignFormProductionMode(rates = mapOf("minecraft:ice" to 72000))), mapOf("minecraft:ice" to "Ice"))
        )
        val two = listOf(
            DesignFormProductionMode(rates = mapOf("minecraft:gravel" to 82901, "minecraft:flint" to null)),
        )
        assertEquals("Gravel 82,901 / hour, and 1 more", whatItMakesSummary(two, emptyMap()))
    }

    @Test
    fun `once it uses something the summary reads Makes N items and uses X (MCO-452, U1)`() {
        val nanoCrop = listOf(
            DesignFormProductionMode(
                rates = mapOf("minecraft:carrot" to 45910, "minecraft:potato" to 45910, "minecraft:torchflower" to 18000,
                    "minecraft:wheat" to 16000, "minecraft:beetroot" to 6650),
                uses = mapOf("minecraft:bone_meal" to null),
            ),
        )
        assertEquals("Makes 5 items · uses Bone Meal", whatItMakesSummary(nanoCrop, mapOf("minecraft:bone_meal" to "Bone Meal")))
    }

    @Test
    fun `using more than it makes is a sentence under Save naming the item, never a refusal (MCO-452, U1)`() {
        val data = DesignFormData(
            productionModes = listOf(
                DesignFormProductionMode(rates = mapOf("minecraft:bone_meal" to 100), uses = mapOf("minecraft:bone_meal" to 2400)),
            ),
        )
        assertEquals(
            "To share it later, it can't use more Bone Meal than it makes. Check the two rates.",
            usesMoreHint(data, mapOf("minecraft:bone_meal" to "Bone Meal")),
        )
        assertEquals(null, usesMoreHint(DesignFormData(), emptyMap()))
    }

    @Test
    fun `About it lists what it holds, or what it asks for`() {
        assertEquals("Image, description, duping, difficulty, links", aboutItSummary(DesignForm(null, DesignFormData())))
        val image = DesignImage(1, 0, file(), 10, 10, file())
        val filled = DesignForm(
            ideaId = 1,
            data = DesignFormData(
                difficulty = IdeaDifficulty.MID_GAME,
                categoryData = mapOf("references" to CategoryValue.MultiSelectValue(setOf("https://youtu.be/x"))),
            ),
            images = listOf(image, image.copy(id = 2, position = 1)),
        )
        assertEquals("2 images · difficulty · 1 link", aboutItSummary(filled))
    }

    @Test
    fun `the hint under Save says what sharing will need, in words`() {
        assertEquals(
            "To share it later, it needs the versions it was built for and who made it, or that you don't know.",
            saveHint(DesignFormData())
        )
        assertEquals(
            "A saved design is private until you share it.",
            saveHint(DesignFormData(versions = DesignVersions.All, author = Author.Unknown))
        )
    }

    private fun v(s: String) = app.mcorg.domain.model.minecraft.MinecraftVersion.fromString(s)

    /** MCO-454, board VA3: overlapping ranges save, and the hint names the two. */
    @Test
    fun `the hint under Save names overlapping ranges, and a note that is missing`() {
        val overlapping = DesignVersions.Some(listOf(VersionSpan(v("1.17"), v("1.21.4")), VersionSpan(v("1.21.3"), null)))
        assertEquals(
            "To share it later, its ranges can't overlap: 1.21.3 to the latest starts inside 1.17 to 1.21.4.",
            saveHint(DesignFormData(versions = overlapping, author = Author.Unknown)),
        )
        val noNote = DesignVersions.Some(listOf(VersionSpan(v("1.21"), null), VersionSpan(v("1.13"), v("1.20.6"), withChanges = true)))
        assertEquals(
            "To share it later, it needs a note on what changes between versions.",
            saveHint(DesignFormData(versions = noNote, author = Author.Unknown)),
        )
    }

    /** Boards VA1 and VA2. */
    @Test
    fun `the versions summary is the card's short form, or says nothing is chosen`() {
        assertEquals("Versions not chosen · credit not set", versionsAndCreditSummary(DesignFormData()))
        val piglin = DesignVersions.Some(listOf(VersionSpan(v("1.21"), null), VersionSpan(v("1.13"), v("1.20.6"), withChanges = true)))
        assertEquals("1.21+, 1.13–1.20.6 with changes · author unknown", versionsAndCreditSummary(DesignFormData(versions = piglin, author = Author.Unknown)))
        assertEquals("All versions · author unknown", versionsAndCreditSummary(DesignFormData(versions = DesignVersions.All, author = Author.Unknown)))
    }

    /** Owner, 2026-12-08: a partly filled section still says what else it holds. */
    @Test
    fun `About it names what it still holds once something is filled, and nothing when empty or full`() {
        assertEquals(emptyList(), aboutItAlso(DesignForm(null, DesignFormData())), "the summary already names every field")
        assertEquals(
            listOf("image", "description", "duping", "difficulty"),
            aboutItAlso(DesignForm(null, DesignFormData(categoryData = mapOf("references" to CategoryValue.MultiSelectValue(setOf("https://youtu.be/x")))))),
        )
        assertEquals(
            listOf("image", "difficulty", "links"),
            aboutItAlso(DesignForm(null, DesignFormData(description = "Ice", dupesBlocks = true))),
        )
    }

    @Test
    fun `What it makes says uses go there too, once it makes something`() {
        assertEquals(listOf("what it uses"), whatItMakesAlso(listOf(DesignFormProductionMode(rates = mapOf("minecraft:ice" to 72000)))))
        assertEquals(emptyList(), whatItMakesAlso(emptyList()))
        assertEquals(
            emptyList(),
            whatItMakesAlso(listOf(DesignFormProductionMode(rates = mapOf("minecraft:carrot" to 1), uses = mapOf("minecraft:bone_meal" to null)))),
        )
    }

    /** MCO-484, board D1. */
    @Test
    fun `About it says what the design dupes`() {
        assertEquals("Dupes blocks", aboutItSummary(DesignForm(ideaId = null, data = DesignFormData(dupesBlocks = true))))
    }

    @Test
    fun `a refusal reads as player copy at the field and in the callout`() {
        val short = ValidationFailure.InvalidLength("name", 3, 100).designFormMessage()
        assertEquals("At least 3 characters.", short.atField)
        assertEquals("The name is too short.", short.inCallout)

        val category = ValidationFailure.InvalidValue("category", listOf("FARM", "STORAGE")).designFormMessage()
        assertEquals("Pick a category.", category.atField)
        assertFalse(category.inCallout.contains("FARM"))

        val storage = ValidationFailure.InvalidValue("categoryData.storageType", listOf("CHEST_HALL")).designFormMessage()
        assertEquals("Storage type isn't one of the options.", storage.inCallout)

        assertEquals("draft-name", designFormAnchor("name"))
        assertEquals(DESIGN_FORM_ID, designFormAnchor("productionRate[0][minecraft:ice]"))
    }

    private fun file() = StoredFile(UUID.randomUUID(), 1, FileKind.IMAGE, "image/jpeg", 10, "0".repeat(64), Instant.EPOCH, FileStatus.OFFERED)
}
