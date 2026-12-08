package app.mcorg.domain.idea

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange

/**
 * The oldest version whose items Seam checks (MCO-454). Works in may go down to 1.12, but nothing
 * before this is ingested, so for those versions Seam takes the author's word.
 */
val ITEMS_CHECKED_FROM: MinecraftVersion.Release = MinecraftVersion.Release(minor = 18, patch = 0)

/**
 * The range an item lookup (search, output check, a category's item options) is scoped to. A
 * range that ends before [ITEMS_CHECKED_FROM] holds no ingested version, and scoping to it would
 * find no item at all, refusing every output of a design for 1.13 to 1.17. It looks in every
 * version instead.
 */
fun MinecraftVersionRange.forItemLookup(): MinecraftVersionRange = when (this) {
    is MinecraftVersionRange.Bounded -> if (to < ITEMS_CHECKED_FROM) MinecraftVersionRange.Unbounded else this
    is MinecraftVersionRange.UpperBounded -> if (to < ITEMS_CHECKED_FROM) MinecraftVersionRange.Unbounded else this
    MinecraftVersionRange.Unbounded, is MinecraftVersionRange.LowerBounded -> this
}
