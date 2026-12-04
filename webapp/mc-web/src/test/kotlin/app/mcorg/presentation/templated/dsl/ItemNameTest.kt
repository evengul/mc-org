package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The one way an item is drawn (MCO-519): glyph, name, muted kind.
 *
 * The last test replaces the per-page `ItemGlyphStylesheetPairingTest` MCO-519 was written
 * against. Since MCO-514 every page links the whole [StylesheetBundle], so "a page that lacks the
 * sheet" cannot happen any more; what can still go wrong is a class the component emits with no
 * rule anywhere in the bundle, which renders exactly as silently.
 */
class ItemNameTest {

    private fun render(block: kotlinx.html.DIV.() -> Unit) = createHTML().div { block() }

    @Test
    fun `the catalog suffix becomes a muted lowercase kind, never a parenthesis`() {
        val html = render { itemName("minecraft:oak_log", "Oak Log (Block)") }

        assertTrue(html.contains("""<span class="item-name__name">Oak Log</span>"""), html)
        assertTrue(html.contains("""<span class="item-name__kind">block</span>"""), html)
        assertFalse(html.contains("(Block)"), html)
    }

    @Test
    fun `a name without the suffix draws no kind`() {
        val html = render { itemName("minecraft:iron_ingot", "Iron Ingot") }

        assertFalse(html.contains("item-name__kind"), html)
    }

    @Test
    fun `a chip draws no kind, as on the design's small-job chips`() {
        val html = render { itemName("minecraft:oak_log", "Oak Log (Block)", ItemSize.CHIP) }

        assertTrue(html.contains("""<span class="item-name__name">Oak Log</span>"""), html)
        assertFalse(html.contains("item-name__kind"), html)
    }

    @Test
    fun `only the catalog's two suffixes are kinds`() {
        assertEquals("Redstone" to "item", itemKind("Redstone (Item)"))
        assertEquals("Redstone" to "block", itemKind("Redstone (Block)"))
        assertEquals("Banner (Pattern)" to null, itemKind("Banner (Pattern)"))
    }

    @Test
    fun `the caller picks the glyph size`() {
        for (size in ItemSize.entries) {
            val html = render { itemName("minecraft:cyan_wool", "Cyan Wool (Block)", size = size) }
            assertTrue(html.contains("""width="${size.px}px" height="${size.px}px""""), "$size: $html")
            assertTrue(html.contains("item-name--${size.px}"), "$size: $html")
        }
    }

    @Test
    fun `the glyph is decoration beside the name, so a reader hears the item once`() {
        val html = render { itemName("minecraft:cyan_wool", "Cyan Wool (Block)") }

        assertTrue(html.contains("""aria-hidden="true""""), html)
        assertFalse(html.contains("aria-label"), html)
        assertTrue(html.contains("item-glyph--cyan"), "the tint still comes from the id: $html")
    }

    @Test
    fun `flags are muted text, and the trailing slot follows them on the same line`() {
        val html = render {
            itemName("minecraft:cobblestone", "Cobblestone (Block)", flags = listOf("farm-scale"), nameClasses = "work-row__item") {
                span("work-row__left") { +"30" }
            }
        }

        assertTrue(html.contains("""<span class="item-name__flag">· farm-scale</span>"""), html)
        assertTrue(html.contains("""class="item-name__name work-row__item""""), html)
        assertTrue(html.indexOf("item-name__flag") < html.indexOf("work-row__left"), html)
        assertFalse(html.contains("badge"), "a flag is not a pill: $html")
    }

    @Test
    fun `every class the component emits has a rule in the stylesheet bundle`() {
        val bundle = StylesheetBundle.build().content
        val html = render {
            ItemSize.entries.forEach { size ->
                itemName("minecraft:oak_log", "Oak Log (Block)", size = size, flags = listOf("farm-scale"))
            }
            itemName("minecraft:seam_not_a_real_item", "Nothing")
        }
        val emitted = Regex("""class="([^"]+)"""").findAll(html)
            .flatMap { it.groupValues[1].split(' ') }
            .toSet()

        assertTrue(emitted.size > 5, "expected the component's classes, got $emitted")
        for (cls in emitted) {
            assertTrue(Regex("""\.${Regex.escape(cls)}\b""").containsMatchIn(bundle), ".$cls has no rule in the bundle")
        }
    }
}
