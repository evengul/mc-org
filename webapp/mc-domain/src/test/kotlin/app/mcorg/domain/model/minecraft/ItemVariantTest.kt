package app.mcorg.domain.model.minecraft

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ItemVariantTest {
    @Test
    fun `a variant id names its base`() {
        assertEquals("minecraft:splash_potion", ItemVariant.baseOf("minecraft:splash_potion/oozing"))
        assertEquals("minecraft:enchanted_book", ItemVariant.baseOf("minecraft:enchanted_book/sharpness/5"))
    }

    @Test
    fun `ids that are not variants have no base`() {
        assertNull(ItemVariant.baseOf("minecraft:potion"))
        assertNull(ItemVariant.baseOf("minecraft:charged_creeper/zombie"))
        assertNull(ItemVariant.baseOf("#minecraft:enchantable/foot_armor"))
        assertEquals("minecraft:stone", ItemVariant.baseOrSelf("minecraft:stone"))
    }

    @Test
    fun `builders strip the namespace of the component value`() {
        assertEquals("minecraft:tipped_arrow/long_poison", ItemVariant.potion(ItemVariant.TIPPED_ARROW, "minecraft:long_poison"))
        assertEquals("minecraft:enchanted_book/mending/1", ItemVariant.enchantedBook("minecraft:mending", 1))
        assertThrows<IllegalArgumentException> { ItemVariant.potion("minecraft:arrow", "minecraft:poison") }
    }

    @Test
    fun `a variant is an item and stacks like its base`() {
        val facts = ItemFacts(
            itemIds = setOf("minecraft:potion", "minecraft:tipped_arrow"),
            maxStackSize = mapOf("minecraft:potion" to 1, "minecraft:tipped_arrow" to 64),
        )
        assertTrue(facts.isItem("minecraft:potion/healing"))
        assertEquals(1, facts.maxStackSizeOf("minecraft:potion/healing"))
        assertEquals(64, facts.maxStackSizeOf("minecraft:tipped_arrow/slowness"))
        assertFalse(facts.isItem("minecraft:splash_potion/healing"))
        assertNull(facts.maxStackSizeOf("minecraft:splash_potion/healing"))
    }
}
