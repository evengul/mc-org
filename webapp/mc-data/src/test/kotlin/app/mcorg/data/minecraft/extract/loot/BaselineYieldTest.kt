package app.mcorg.data.minecraft.extract.loot

import app.mcorg.data.minecraft.TestUtils.assertResultSuccess
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import java.util.stream.Stream

/**
 * What one attempt yields for the **baseline player** (MCO-647): the right tool for the job, no
 * Silk Touch, no shears, Fortune 0 and Looting 0, killing the mob themselves. Each row is a real
 * table from [RealLootTables], read in both its 1.21.4 and its 26.3 spelling.
 *
 * A drop the baseline player only gets with Silk Touch or shears is stored at what a player with
 * that tool gets (MCO-651). `null` means the item is obtainable from the table only under a
 * circumstance no tool arranges (a skeleton's arrow, a lightning strike, a frog), so the table
 * stores no rate for it.
 */
class BaselineYieldTest {

    @ParameterizedTest(name = "{0} {1} -> {2} = {3}")
    @MethodSource("rows")
    fun `a table yields what the baseline player gets per attempt`(version: String, table: String, item: String, expected: Double?) {
        val json = tables.getValue(version)[table] ?: fail("no $table in RealLootTables for $version")
        val parser = LootTableParser(Path.of("/nonexistent"), MinecraftVersion.Release.fromString(version))
        val source = assertResultSuccess(runBlocking { parser.parse(Json.parseToJsonElement(json), "$table.json") })
        val quantity = source.producedItems.firstOrNull { it.first.id == item }?.second
            ?: fail("$item is not produced by $table at all; produced: ${source.producedItems.map { it.first.id to it.second }}")
        when (expected) {
            null -> assertEquals(ResourceQuantity.Unknown, quantity, "$item from $table")
            else -> {
                val actual = (quantity as? ResourceQuantity.ExpectedYield)?.expected
                    ?: fail("$item from $table: expected $expected, was $quantity")
                assertEquals(expected, actual, 1e-6, "$item from $table")
            }
        }
    }

    companion object {
        private val tables = mapOf("1.21.4" to RealLootTables.v1_21_4, "26.3" to RealLootTables.v26_3)

        private const val BINOMIAL_SEEDS = 3 * 0.5714286 // binomial_with_bonus_count at Fortune 0: extra x probability

        /** table, item, expected yield per attempt (null = obtainable, rate not stored). */
        private val expectations: List<Triple<String, String, Double?>> = listOf(
            // The issue's table.
            Triple("entities/wither_skeleton", "minecraft:wither_skeleton_skull", 0.025),
            Triple("entities/zombie", "minecraft:iron_ingot", 0.025 / 3),       // rare pool, one of three entries
            Triple("entities/rabbit", "minecraft:rabbit_foot", 0.1),
            Triple("entities/shulker", "minecraft:shulker_shell", 0.5),
            Triple("entities/turtle", "minecraft:bowl", null),                   // killed by lightning only
            Triple("blocks/oak_leaves", "minecraft:apple", 0.005),
            Triple("blocks/oak_leaves", "minecraft:stick", 0.02 * 1.5),
            Triple("blocks/short_grass", "minecraft:wheat_seeds", 0.125),
            Triple("blocks/potatoes", "minecraft:poisonous_potato", 0.02),
            // A mature crop: one from the first pool, then 1 + binomial(3, 4/7) from the second.
            // The issue says 2.71, which counts the second pool alone.
            Triple("blocks/potatoes", "minecraft:potato", 2 + BINOMIAL_SEEDS),
            Triple("blocks/carrots", "minecraft:carrot", 2 + BINOMIAL_SEEDS),
            Triple("blocks/oak_slab", "minecraft:oak_slab", 1.0),                // a single slab, not a double
            Triple("blocks/sea_pickle", "minecraft:sea_pickle", 1.0),            // one pickle
            Triple("blocks/gravel", "minecraft:flint", 0.1),
            Triple("entities/spider", "minecraft:spider_eye", 1.0 / 3),          // uniform -1..1 on integers, clamped at 0

            // The rest of each family the rules decide.
            Triple("blocks/oak_leaves", "minecraft:oak_sapling", 0.05),
            Triple("blocks/oak_leaves", "minecraft:oak_leaves", 1.0),            // with shears or Silk Touch
            Triple("blocks/gravel", "minecraft:gravel", 0.9),                    // the alternative when flint does not drop
            Triple("blocks/glass", "minecraft:glass", 1.0),                      // with Silk Touch
            Triple("entities/spider", "minecraft:string", 1.0),
            Triple("entities/cave_spider", "minecraft:spider_eye", 1.0 / 3),
            Triple("entities/creeper", "minecraft:gunpowder", 1.0),
            Triple("entities/creeper", "#minecraft:creeper_drop_music_discs", null), // killed by a skeleton
            Triple("entities/magma_cube", "minecraft:pearlescent_froglight", null),  // eaten by a frog
            Triple("entities/magma_cube", "minecraft:magma_cream", 0.25),         // a big cube: -2..1, only 1 counts
            Triple("blocks/brown_mushroom_block", "minecraft:brown_mushroom", 3.0 / 9), // uniform -6..2: only 1 and 2 count
            Triple("blocks/brown_mushroom_block", "minecraft:brown_mushroom_block", 1.0), // with Silk Touch
            Triple("blocks/wheat", "minecraft:wheat", 1.0),                      // mature: wheat, not the seed alternative
            Triple("blocks/wheat", "minecraft:wheat_seeds", 1 + BINOMIAL_SEEDS),
            Triple("blocks/sweet_berry_bush", "minecraft:sweet_berries", 2.5),   // age 3, the pool's own set_count 2..3
            Triple("blocks/nether_wart", "minecraft:nether_wart", 3.0),          // age 3: 2..4
            Triple("blocks/cocoa", "minecraft:cocoa_beans", 3.0),                // age 2
            Triple("blocks/melon_stem", "minecraft:melon_seeds", 3 * 0.53333336), // age 7: binomial(3, 8/15)
            Triple("blocks/mangrove_propagule", "minecraft:mangrove_propagule", 1.0), // age 4, hanging and grown
            Triple("blocks/pitcher_crop", "minecraft:pitcher_plant", 1.0),       // age 4, lower half
            Triple("blocks/composter", "minecraft:bone_meal", 1.0),              // level 8, full
            Triple("blocks/composter", "minecraft:composter", 1.0),
            Triple("blocks/candle", "minecraft:candle", 1.0),
            Triple("blocks/pink_petals", "minecraft:pink_petals", 1.0),
            Triple("blocks/resin_clump", "minecraft:resin_clump", 1.0),          // one face
            Triple("blocks/snow", "minecraft:snowball", 1.0),                    // one layer
            Triple("blocks/white_bed", "minecraft:white_bed", 1.0),              // the head drops it, once
            Triple("blocks/oak_door", "minecraft:oak_door", 1.0),                // the lower half drops it, once
            Triple("blocks/tall_grass", "minecraft:wheat_seeds", 0.125),         // the lower half, upper half above it
            Triple("blocks/tall_grass", "minecraft:short_grass", 2.0),           // with shears, once
            Triple("blocks/short_grass", "minecraft:short_grass", 1.0),          // with shears
            Triple("blocks/tnt", "minecraft:tnt", 1.0),
            Triple("blocks/pale_moss_carpet", "minecraft:pale_moss_carpet", 1.0),
            Triple("blocks/cave_vines", "minecraft:glow_berries", 1.0),          // a vine with berries
            Triple("blocks/decorated_pot", "minecraft:decorated_pot", 1.0),      // not cracked
        )

        @JvmStatic
        fun rows(): Stream<Arguments> = tables.keys.flatMap { version ->
            expectations.map { (table, item, expected) -> Arguments.of(version, table, item, expected) }
        }.stream()
    }
}
