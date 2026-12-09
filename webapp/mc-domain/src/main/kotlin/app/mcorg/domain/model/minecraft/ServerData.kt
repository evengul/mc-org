package app.mcorg.domain.model.minecraft

import app.mcorg.domain.model.resources.ResourceSource

data class ServerData(
    val version: MinecraftVersion.Release,
    val items: List<MinecraftId>,
    val sources: List<ResourceSource>,
    /**
     * Which catalog ids are items, and how many stack. Null when they are unknown, so the store
     * leaves both columns empty rather than guess: only test fixtures build [ServerData] without
     * it, and ingestion always extracts it.
     */
    val itemFacts: ItemFacts? = null,
)

/**
 * Per-version facts from Mojang's data generator (MCO-706).
 *
 * Kept beside [Item] rather than on it. [Item] is an id and a name that the planner's graph
 * compares by value, so a stack size on it would make the same id unequal to itself depending on
 * which path built it.
 *
 * @property itemIds the `minecraft:item` registry. A catalog id outside it is a block with no item
 *   form (wall signs, crop blocks, candle cakes) or a synthetic id.
 * @property maxStackSize the default stack size of every id in [itemIds], and of nothing else.
 */
data class ItemFacts(
    val itemIds: Set<String>,
    val maxStackSize: Map<String, Int>,
) {
    /**
     * A variant ([ItemVariant]) is an item exactly when its base is, and stacks like it: the
     * component that tells potions apart does not change the item. Without this every variant reads
     * as "not an item", and every catalog read (`is_item IS NOT FALSE`) hides it (MCO-444).
     */
    fun isItem(id: String): Boolean = ItemVariant.baseOrSelf(id) in itemIds

    fun maxStackSizeOf(id: String): Int? = if (isItem(id)) maxStackSize[ItemVariant.baseOrSelf(id)] else null
}
