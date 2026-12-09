package app.mcorg.nbt.util

/**
 * How many items one placed cell costs, read from the block's state (MCO-708).
 *
 * A schematic's palette names a block *state*, not just a block, and the state can change what
 * the cell costs. Counting every cell as one of its name got two families wrong:
 *
 * * **Two-cell blocks counted twice.** A door, a bed, a tall plant (sunflower, lilac, tall
 *   grass, small dripleaf, pitcher plant, …) is one item that fills two cells. Only one half
 *   carries the cost: `half=lower` for `half=upper|lower`, `part=foot` for a bed. Stairs and
 *   trapdoors also have `half`, but as `top|bottom`, which the rule never matches.
 * * **Multi-item cells counted once.** A double slab is two slabs, and a cell of candles, sea
 *   pickles, turtle eggs, pink petals, wildflowers or leaf litter holds 1–4 of its item. A snow
 *   cell of `layers=1–8` is that many snow items: one item places one layer, so three layers are
 *   three, not a snow block.
 *
 * Litematica's own material list does the same, and is the reference to check against.
 *
 * Known limit: the rule is per cell, so a region that holds only a door's upper half (its edge
 * runs through the doorway) lists no door. Splitting a door across two regions still counts one.
 *
 * Anything not named here costs one item per cell. Mapping a placed *form* to a different item
 * (a wall sign to a sign, water to a bucket) is not this file's job: that is `PlacedBlocks.kt`
 * in mc-web, which runs on the names this produces.
 */
internal object BlockStateCount {

    /** State properties whose value is the number of items in the cell. */
    private val COUNT_PROPERTIES = listOf(
        "candles",
        "pickles",
        "eggs",
        "flower_amount",
        "segment_amount",
        "layers",
    )

    fun itemsPerCell(name: String, properties: Map<String, String>): Int {
        if (properties.isEmpty()) return 1

        // The upper half of a door or a tall plant, and a bed's head, are placed by the item that
        // places the other half.
        if (properties["half"] == "upper") return 0
        if (properties["part"] == "head") return 0

        if (properties["type"] == "double" && name.endsWith("_slab")) return 2

        for (property in COUNT_PROPERTIES) {
            val amount = properties[property]?.toIntOrNull() ?: continue
            if (amount > 0) return amount
        }

        return 1
    }
}
