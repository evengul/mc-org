package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.resources.CarriedBoxes
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The line that says who is carrying a project's tagged shulker boxes (MCO-548). It is read by
 * someone who went to the storage and found boxes gone, so it has to name the player and say the
 * counts are not wrong for it.
 */
class CarriedTextTest {

    @Test
    fun `one player with one box`() {
        assertEquals(
            "Even is carrying 1 tagged shulker box. What is in it still counts.",
            carriedText(listOf(CarriedBoxes("Even", 1))),
        )
    }

    @Test
    fun `several players are all named, most boxes first as the query orders them`() {
        assertEquals(
            "Even is carrying 3 tagged shulker boxes; Alex 1. What is in them still counts.",
            carriedText(listOf(CarriedBoxes("Even", 3), CarriedBoxes("Alex", 1))),
        )
    }

    @Test
    fun `a carrier who deleted their account is not named`() {
        assertEquals(
            "Someone is carrying 2 tagged shulker boxes; Alex 1. What is in them still counts.",
            carriedText(listOf(CarriedBoxes(null, 2), CarriedBoxes("Alex", 1))),
        )
        assertEquals(
            "Alex is carrying 1 tagged shulker box; someone 1. What is in them still counts.",
            carriedText(listOf(CarriedBoxes("Alex", 1), CarriedBoxes(null, 1))),
        )
    }

    // MCO-628: a box in an ender chest is not on the player, and the line has to say which.

    @Test
    fun `a box in an ender chest says whose ender chest, not who is carrying it`() {
        assertEquals(
            "1 tagged shulker box is in Even's ender chest. What is in it still counts.",
            carriedText(listOf(CarriedBoxes("Even", 1, inEnderChest = true))),
        )
        assertEquals(
            "2 tagged shulker boxes are in Even's ender chest; 1 in Alex's. What is in them still counts.",
            carriedText(listOf(CarriedBoxes("Even", 2, inEnderChest = true), CarriedBoxes("Alex", 1, inEnderChest = true))),
        )
    }

    @Test
    fun `boxes carried and boxes in ender chests are separate sentences, whatever order they come in`() {
        assertEquals(
            "Alex is carrying 1 tagged shulker box. 2 tagged shulker boxes are in Even's ender chest. " +
                "What is in them still counts.",
            carriedText(listOf(CarriedBoxes("Even", 2, inEnderChest = true), CarriedBoxes("Alex", 1))),
        )
    }

    @Test
    fun `an ender chest whose owner deleted their account is someone's`() {
        assertEquals(
            "1 tagged shulker box is in someone's ender chest. What is in it still counts.",
            carriedText(listOf(CarriedBoxes(null, 1, inEnderChest = true))),
        )
    }
}
