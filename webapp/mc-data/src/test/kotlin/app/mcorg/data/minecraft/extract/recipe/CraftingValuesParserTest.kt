package app.mcorg.data.minecraft.extract.recipe

import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CraftingValuesParserTest {

    private fun parse(jsonString: String): Result<*, Pair<String, List<List<String>>>> = runBlocking {
        CraftingValuesParser.parse(Json.parseToJsonElement(jsonString), "test.json")
    }

    @Test
    fun `parses ingredients as primitives`() {
        val json = """
        {
            "result": "minecraft:oak_planks",
            "ingredients": ["minecraft:oak_log"]
        }
        """
        val (resultId, ingredients) = assertResultSuccess(parse(json))
        assertEquals("minecraft:oak_planks", resultId)
        assertEquals(1, ingredients.size)
        assertEquals(listOf("minecraft:oak_log"), ingredients[0])
    }

    @Test
    fun `parses multiple ingredients`() {
        val json = """
        {
            "result": "minecraft:stick",
            "ingredients": ["minecraft:oak_planks", "minecraft:oak_planks"]
        }
        """
        val (resultId, ingredients) = assertResultSuccess(parse(json))
        assertEquals("minecraft:stick", resultId)
        assertEquals(2, ingredients.size)
    }

    @Test
    fun `parses ingredients as objects with item field`() {
        val json = """
        {
            "result": "minecraft:torch",
            "ingredients": [
                {"item": "minecraft:coal"},
                {"item": "minecraft:stick"}
            ]
        }
        """
        val (_, ingredients) = assertResultSuccess(parse(json))
        assertEquals(2, ingredients.size)
        assertEquals(listOf("minecraft:coal"), ingredients[0])
        assertEquals(listOf("minecraft:stick"), ingredients[1])
    }

    @Test
    fun `parses ingredients as objects with tag field`() {
        val json = """
        {
            "result": "minecraft:chest",
            "ingredients": [
                {"tag": "minecraft:planks"}
            ]
        }
        """
        val (_, ingredients) = assertResultSuccess(parse(json))
        assertEquals(1, ingredients.size)
        assertEquals(listOf("#minecraft:planks"), ingredients[0])
    }

    @Test
    fun `parses ingredient arrays as alternatives`() {
        val json = """
        {
            "result": "minecraft:wooden_sword",
            "ingredients": [
                ["minecraft:oak_planks", "minecraft:birch_planks"],
                "minecraft:stick"
            ]
        }
        """
        val (_, ingredients) = assertResultSuccess(parse(json))
        assertEquals(2, ingredients.size)
        assertTrue(ingredients[0].contains("minecraft:oak_planks"))
        assertTrue(ingredients[0].contains("minecraft:birch_planks"))
        assertEquals(listOf("minecraft:stick"), ingredients[1])
    }

    @Test
    fun `fails when ingredients are missing`() {
        val json = """{"result": "minecraft:stone"}"""
        assertResultFailure(parse(json))
    }

    @Test
    fun `fails when result id is missing`() {
        val json = """{"ingredients": ["minecraft:stone"]}"""
        assertResultFailure(parse(json))
    }

    // MCO-648: an unreadable ingredient used to be dropped with a warning, storing the recipe
    // with fewer ingredients than it takes. Each of these must fail the file instead.

    @Test
    fun `fails when an ingredient holds no readable item reference`() {
        val json = """
        {
            "result": "minecraft:torch",
            "ingredients": [{"ingredient": "minecraft:coal"}, "minecraft:stick"]
        }
        """
        assertResultFailure(parse(json))
    }

    @Test
    fun `fails when one alternative in an ingredient list is unreadable`() {
        val json = """
        {
            "result": "minecraft:wooden_sword",
            "ingredients": [["minecraft:oak_planks", {"ingredient": "minecraft:birch_planks"}], "minecraft:stick"]
        }
        """
        assertResultFailure(parse(json))
    }

    @Test
    fun `fails when an ingredient list of alternatives is empty`() {
        val json = """
        {
            "result": "minecraft:wooden_sword",
            "ingredients": [[], "minecraft:stick"]
        }
        """
        assertResultFailure(parse(json))
    }

    // MCO-648, from review: an item reference must be a non-blank string.

    @Test
    fun `fails when an ingredient is a number`() {
        assertResultFailure(parse("""{"result": "minecraft:stick", "ingredients": ["minecraft:oak_planks", 5]}"""))
    }

    @Test
    fun `fails when an ingredient is an empty string`() {
        assertResultFailure(parse("""{"result": "minecraft:stick", "ingredients": ["minecraft:oak_planks", ""]}"""))
    }

    @Test
    fun `fails when an object ingredient's item is not a string`() {
        assertResultFailure(parse("""{"result": "minecraft:stick", "ingredients": [{"item": true}]}"""))
    }
}
