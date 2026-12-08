package app.mcorg.presentation.templated.dsl

import app.mcorg.item.ItemGlyph
import app.mcorg.item.ItemGlyphSprites
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A glyph on the page is a `<use>` of one sprite, not an inline copy of its drawing (MCO-655).
 *
 * The sprite is fetched by URL, so what breaks silently is a symbol the page asks for and the
 * sprite does not have: the glyph is then blank, with no error anywhere. These pin that every name
 * a glyph can ask for is in the sprite.
 */
class ItemGlyphSpriteTest {

    private val sprite = ItemGlyphSprites.sprite.content

    @Test
    fun `the sprite holds a symbol for every glyph and for the unmapped mark`() {
        val ids = Regex("""<symbol id="([^"]+)" viewBox="0 0 48 48">""").findAll(sprite).map { it.groupValues[1] }.toSet()
        assertEquals(ItemGlyph.ALL.map { it.name }.toSet() + ItemGlyphSprites.UNMAPPED, ids)
    }

    @Test
    fun `a glyph draws its symbol from the sprite and carries no drawing of its own`() {
        val html = createHTML().div { itemGlyph("minecraft:cyan_wool") }

        val name = ItemGlyph.resolve("minecraft:cyan_wool")!!.name
        assertContains(html, """<use href="${ItemGlyphSprites.sprite.href}#$name"/>""")
        assertContains(html, "item-glyph--cyan")
        assertFalse(html.contains("<path"), html)
        assertFalse(html.contains("stroke="), "the shared paint is CSS on .item-glyph: $html")
        assertContains(html, """width="16px" height="16px"""")
    }

    @Test
    fun `an id no rule covers draws the unmapped symbol`() {
        val html = createHTML().div { itemGlyph("minecraft:definitely_not_an_item_xyz") }

        assertContains(html, "item-glyph--unmapped")
        assertContains(html, "#${ItemGlyphSprites.UNMAPPED}\"")
    }

    @Test
    fun `a labelled glyph is still announced as an image`() {
        val html = createHTML().div { itemGlyph("minecraft:cyan_wool", labelled = true) }

        assertContains(html, """role="img" aria-label="cyan_wool"""")
    }

    @Test
    fun `the sprite is served under the asset bundles' content-hashed scheme`() {
        assertTrue(ItemGlyphSprites.sprite.href.startsWith(AssetBundle.HREF_PREFIX), ItemGlyphSprites.sprite.href)
        assertEquals(ItemGlyphSprites.sprite.version, ItemGlyphSprites.versionOf(ItemGlyphSprites.sprite.href))
        assertEquals(null, ItemGlyphSprites.versionOf(StylesheetBundle.href()))
    }
}
