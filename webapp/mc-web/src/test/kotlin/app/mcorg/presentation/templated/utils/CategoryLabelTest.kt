package app.mcorg.presentation.templated.utils

import app.mcorg.domain.model.idea.IdeaCategory
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class CategoryLabelTest {

    @Test
    fun `TNT stays an acronym`() {
        assertEquals("TNT", IdeaCategory.TNT.label())
    }

    @Test
    fun `a two-word category is sentence case`() {
        assertEquals("Cart tech", IdeaCategory.CART_TECH.label())
    }

    @Test
    fun `a one-word category is capitalised`() {
        assertEquals("Slimestone", IdeaCategory.SLIMESTONE.label())
    }

    @Test
    fun `no category is an empty label`() {
        assertEquals("", (null as IdeaCategory?).label())
    }
}
