package app.mcorg.data.minecraft.extract

import app.mcorg.data.minecraft.TestUtils.assertResultFailure
import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * Inline-JSON tests for one trade file. The real-data suite is [ExtractVillagerTradesStepTest];
 * these pin what the parser does with input no shipped version has yet (MCO-648).
 */
class ExtractVillagerTradesUnitTest {

    private fun parse(json: String): Result<*, ResourceSource> = runBlocking {
        ExtractVillagerTradesStep.parseFile(json, "librarian/1/test.json")
    }

    private fun trade(wants: String = """{"id": "minecraft:paper", "count": 24}""", extra: String = ""): String =
        """{"wants": $wants, "gives": {"id": "minecraft:emerald", "count": 1}$extra}"""

    @Test
    fun `a trade without additional_wants has one required item`() {
        val source = assertResultSuccess(parse(trade()))
        assertEquals(listOf("minecraft:paper"), source.requiredItems.map { it.first.id })
        assertEquals(ResourceQuantity.ItemQuantity(24), source.requiredItems.single().second)
    }

    @Test
    fun `additional_wants becomes a second required item`() {
        val source = assertResultSuccess(
            parse(trade(extra = """, "additional_wants": {"id": "minecraft:book", "count": 1}"""))
        )
        assertEquals(listOf("minecraft:paper", "minecraft:book"), source.requiredItems.map { it.first.id })
    }

    @Test
    fun `a count of zero is a runtime-calculated price`() {
        val source = assertResultSuccess(parse(trade(wants = """{"id": "minecraft:emerald", "count": 0}""")))
        assertEquals(ResourceQuantity.RuntimeCalculation, source.requiredItems.single().second)
    }

    @Test
    fun `a count written as a float is read as an integer`() {
        val source = assertResultSuccess(parse(trade(wants = """{"id": "minecraft:paper", "count": 20.0}""")))
        assertEquals(ResourceQuantity.ItemQuantity(20), source.requiredItems.single().second)
    }

    @Test
    fun `a missing count is one`() {
        val source = assertResultSuccess(parse(trade(wants = """{"id": "minecraft:paper"}""")))
        assertEquals(ResourceQuantity.ItemQuantity(1), source.requiredItems.single().second)
    }

    // MCO-648: a malformed additional_wants used to be treated as absent, so the trade was
    // stored as costing less than it does.

    @Test
    fun `fails when additional_wants is not an object`() {
        assertResultFailure(parse(trade(extra = """, "additional_wants": "minecraft:book"""")))
    }

    @Test
    fun `fails when additional_wants has no id`() {
        assertResultFailure(parse(trade(extra = """, "additional_wants": {"item": "minecraft:book", "count": 1}""")))
    }

    // MCO-648, found alongside: a count the parser could not read used to become 1.

    @Test
    fun `fails when a count is not a number`() {
        assertResultFailure(parse(trade(wants = """{"id": "minecraft:paper", "count": "lots"}""")))
    }

    @Test
    fun `fails when a count is an object`() {
        assertResultFailure(
            parse(trade(wants = """{"id": "minecraft:paper", "count": {"type": "minecraft:uniform", "min": 1, "max": 3}}"""))
        )
    }

    @Test
    fun `fails when a count is negative`() {
        assertResultFailure(parse(trade(wants = """{"id": "minecraft:paper", "count": -4}""")))
    }
}
