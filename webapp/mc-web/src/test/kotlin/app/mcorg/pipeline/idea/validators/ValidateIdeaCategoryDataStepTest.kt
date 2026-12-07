package app.mcorg.pipeline.idea.validators

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.commonsteps.GetItemsInVersionRangeStep
import app.mcorg.pipeline.TestUtils
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.mockk.coEvery
import io.mockk.mockkObject
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers the slim category schema (MCO-204): a handful of filterable fields per category
 * plus the free-form `specs` block. Nothing but the CART_TECH discriminator is required —
 * import speed is the point.
 */
class ValidateIdeaCategoryDataStepTest {

    private fun createParameters(vararg pairs: Pair<String, List<String>>): Parameters {
        val builder = ParametersBuilder()
        pairs.forEach { (key, values) ->
            values.forEach { value -> builder.append(key, value) }
        }
        return builder.build()
    }

    companion object {
        @JvmStatic
        @BeforeAll
        fun setup() {
            mockkObject(GetItemsInVersionRangeStep)
            coEvery { GetItemsInVersionRangeStep.process(any()) } returns Result.success(
                listOf(
                    Item("minecraft:iron_ingot", "Iron Ingot"),
                    Item("minecraft:diamond", "Diamond"),
                    Item("minecraft:gold_ingot", "Gold Ingot")
                )
            )
        }
    }

    // --- Selects ---

    @Test
    fun `select field with valid option returns success`() {
        val params = createParameters("categoryData.storageType" to listOf("chest_hall"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.STORAGE)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        assertEquals(CategoryValue.TextValue("chest_hall"), result["storageType"])
    }

    @Test
    fun `select field with invalid option returns failure`() {
        val params = createParameters("categoryData.storageType" to listOf("invalid-option"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.STORAGE)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertTrue(result.any {
            it is ValidationFailure.InvalidFormat && it.message?.contains("Invalid option") == true
        })
    }

    @Test
    fun `required select missing returns failure`() {
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.CART_TECH)

        val result = TestUtils.executeAndAssertFailure(step, Parameters.Empty)

        assertEquals(1, result.size)
        assertTrue(result.any {
            it is ValidationFailure.MissingParameter && it.parameterName == "cartTechType"
        })
    }

    // --- Multi-select ---

    @Test
    fun `multi-select field with valid options returns success`() {
        val params = createParameters("categoryData.materials[]" to listOf("Stone", "Wood", "Glass"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.BUILD)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        val materials = assertIs<CategoryValue.MultiSelectValue>(result["materials"]).values
        assertEquals(setOf("Stone", "Wood", "Glass"), materials)
    }

    @Test
    fun `multi-select field with invalid option returns failure`() {
        val params = createParameters("categoryData.materials[]" to listOf("Stone", "Unobtanium"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.BUILD)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertTrue(result.any {
            it is ValidationFailure.InvalidFormat && it.message?.contains("Invalid option for multi-select") == true
        })
    }

    @Test
    fun `blank values in multi-select are filtered out`() {
        val params = createParameters("categoryData.materials[]" to listOf("Stone", "", "Glass", "  "))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.BUILD)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        val materials = assertIs<CategoryValue.MultiSelectValue>(result["materials"]).values
        assertEquals(setOf("Stone", "Glass"), materials)
    }

    // --- Specs block: the free-form label -> value replacement for typed fields ---

    @Test
    fun `specs with matching labels and values returns success`() {
        val params = createParameters(
            "categoryData.specs.key[]" to listOf("TNT per piston", "Remaining fuse"),
            "categoryData.specs.value[]" to listOf("10", "21gt")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.TNT)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        val specs = assertIs<CategoryValue.MapValue>(result["specs"]).value
        assertEquals(CategoryValue.TextValue("10"), specs["TNT per piston"])
        assertEquals(CategoryValue.TextValue("21gt"), specs["Remaining fuse"])
    }

    @Test
    fun `specs with mismatched labels and values returns failure`() {
        val params = createParameters(
            "categoryData.specs.key[]" to listOf("a", "b", "c"),
            "categoryData.specs.value[]" to listOf("1", "2")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.TNT)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertTrue(result.any {
            it is ValidationFailure.InvalidFormat && it.message?.contains("Mismatched number of keys and values") == true
        })
    }

    @Test
    fun `specs rows with a blank label are skipped`() {
        val params = createParameters(
            "categoryData.specs.key[]" to listOf("Width", "", "Precision"),
            "categoryData.specs.value[]" to listOf("15", "ignored", "1e-9")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.TNT)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        val specs = assertIs<CategoryValue.MapValue>(result["specs"]).value
        assertEquals(2, specs.size)
        assertEquals(CategoryValue.TextValue("15"), specs["Width"])
        assertEquals(CategoryValue.TextValue("1e-9"), specs["Precision"])
    }

    @Test
    fun `specs rows with a blank value are skipped`() {
        val params = createParameters(
            "categoryData.specs.key[]" to listOf("Width", "Precision"),
            "categoryData.specs.value[]" to listOf("15", "")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.TNT)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        val specs = assertIs<CategoryValue.MapValue>(result["specs"]).value
        assertEquals(mapOf<String, CategoryValue>("Width" to CategoryValue.TextValue("15")), specs)
    }

    @Test
    fun `entirely blank specs block is omitted`() {
        val params = createParameters(
            "categoryData.specs.key[]" to listOf(""),
            "categoryData.specs.value[]" to listOf("")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.TNT)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        assertNull(result["specs"])
    }

    // --- References ---

    @Test
    fun `references parse as a comma-separated list`() {
        val params = createParameters(
            "categoryData.references" to listOf("https://youtu.be/abc, https://example.com/schematic")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        val references = assertIs<CategoryValue.MultiSelectValue>(result["references"]).values
        assertEquals(setOf("https://youtu.be/abc", "https://example.com/schematic"), references)
    }

    // --- Retired fields and general parameter handling ---

    @Test
    fun `retired field returns unknown field failure`() {
        val params = createParameters("categoryData.playersRequired" to listOf("1"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertEquals(1, result.size)
        val error = assertIs<ValidationFailure.CustomValidation>(result.first())
        assertContains(error.message, "Unknown field provided: playersRequired")
    }

    /** MCO-440 demoted these; the form no longer renders them, so a post carrying one is stale. */
    @Test
    fun `demoted fields return unknown field failures`() {
        val params = createParameters(
            "categoryData.size.x" to listOf("16"),
            "categoryData.tileable" to listOf("true"),
            "categoryData.directional" to listOf("true"),
            "categoryData.afkable" to listOf("true"),
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertEquals(
            setOf("size", "tileable", "directional", "afkable").map { "Unknown field provided: $it" }.toSet(),
            result.map { assertIs<ValidationFailure.CustomValidation>(it).message }.toSet()
        )
    }

    @Test
    fun `unknown field returns failure`() {
        val params = createParameters(
            "categoryData.unknownField" to listOf("some value"),
            "categoryData.references" to listOf("https://youtu.be/abc")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertEquals(1, result.size)
        val error = assertIs<ValidationFailure.CustomValidation>(result.first())
        assertContains(error.message, "Unknown field provided: unknownField")
    }

    @Test
    fun `non-category-data parameters are ignored`() {
        val params = createParameters(
            "title" to listOf("Iron Farm"),
            "description" to listOf("A simple iron farm"),
            "categoryData.references" to listOf("https://youtu.be/abc")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        assertEquals(setOf("references"), result.keys)
    }

    @Test
    fun `single value field submitted as array ignores value`() {
        val params = createParameters("categoryData.storageType[]" to listOf("chest_hall", "bulk_storage"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.STORAGE)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        assertNull(result["storageType"])
    }

    @Test
    fun `multiple values for single value field returns failure`() {
        val params = createParameters("categoryData.storageType" to listOf("chest_hall", "bulk_storage"))
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.STORAGE)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertTrue(result.any {
            it is ValidationFailure.InvalidFormat && it.message?.contains("Expected single value") == true
        })
    }

    @Test
    fun `empty parameters succeed for categories with no required fields`() {
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertSuccess(step, Parameters.Empty)

        assertTrue(result.isEmpty())
    }

    @Test
    fun `a fully blank form stores nothing`() {
        val params = ParametersBuilder().apply {
            append("categoryData.specs.key[]", "")
            append("categoryData.specs.value[]", "")
            append("categoryData.references", "")
        }.build()
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        assertTrue(result.isEmpty(), "Expected no category data, got $result")
    }

    @Test
    fun `all validation failures are collected before returning`() {
        val params = createParameters(
            "categoryData.storageType" to listOf("invalid-option"),
            "categoryData.specs.key[]" to listOf("Villagers", "Golems"),
            "categoryData.specs.value[]" to listOf("3")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.STORAGE)

        val result = TestUtils.executeAndAssertFailure(step, params)

        assertEquals(2, result.size)
        assertTrue(result.none { it is ValidationFailure.CustomValidation && it.message?.startsWith("Unknown field") == true })
    }

    @Test
    fun `a complete farm submission is decoded`() {
        val params = createParameters(
            "categoryData.specs.key[]" to listOf("Villagers"),
            "categoryData.specs.value[]" to listOf("3"),
            "categoryData.references" to listOf("https://youtu.be/abc")
        )
        val step = ValidateIdeaCategoryDataStep(IdeaCategory.FARM)

        val result = TestUtils.executeAndAssertSuccess(step, params)

        assertEquals(
            // productionRate left the schema in MCO-412 — production is relational now — and
            // size and the toggles in MCO-440.
            setOf("specs", "references"),
            result.keys
        )
        val specs = assertIs<CategoryValue.MapValue>(result["specs"]).value
        assertEquals(CategoryValue.TextValue("3"), specs["Villagers"])
    }
}
