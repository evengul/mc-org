package app.mcorg.data.minecraft.extract

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.ItemVariant
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.domain.model.resources.ResourceSource.SourceType

/**
 * Hardcoded acquisition sources for items Mojang's data files don't describe — in-world
 * transforms (place concrete powder next to water, strip a log, make mud), growing a crop,
 * tool-based world collection (fill a bucket, break ice), bee harvesting, and the wither's
 * nether star.
 *
 * These are plain [ResourceSource]s appended to the extracted recipe/loot/trade sources in
 * [ExtractResourceSources]; they are stored and graph-built exactly like real ones, so the
 * planner needs no special-casing. Filenames use a `synthetic/` prefix so they never collide
 * with real loot/recipe files and read clearly in the drill.
 *
 * Item display names are left blank; they resolve from the version's item catalog on load
 * (`LoadResourceSourcesForVersionStep`), the same as recipe-parser output.
 *
 * **Version-filtered.** [all] takes the version's item registry and drops any entry naming an
 * id that version doesn't have, so 1.18 never gains a phantom `stripped_cherry_log`. Entries
 * are therefore written for the newest version and prune themselves backwards — the further
 * back the supported range goes, the more this carries.
 *
 * **Relationship to `minecraft:block_transformer` (26.3+).** From 26.3 the jar carries log
 * stripping, tilling and path-making as data, and [BlockTransformers] extracts them (MCO-711).
 * [all] then drops the entries here that the data replaces ([isToolTransform]); earlier versions
 * keep them, since for those the interaction is game code. Everything else stays on this registry
 * in every version. See
 * `documentation/work-documents/gathering-planner/block-transformer-analysis.md`.
 */
object SyntheticSources {

    /** The entries [BlockTransformers] replaces from [BlockTransformers.FIRST_VERSION]: axe, hoe and shovel. */
    internal fun isToolTransform(filename: String): Boolean =
        filename.startsWith("synthetic/stripped_") ||
            filename == "synthetic/dirt_path.json" ||
            filename == "synthetic/farmland.json"

    /** Mobs a water bucket picks up, each into `<mob>_bucket` (MCO-853). */
    private val BUCKETABLE_MOBS = listOf("cod", "salmon", "pufferfish", "tropical_fish", "axolotl", "tadpole")

    /** The 16 dye colours, each with a `<color>_concrete_powder` -> `<color>_concrete` mechanic. */
    private val DYE_COLORS = listOf(
        "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
        "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
    )

    /**
     * Blocks an axe strips into a `stripped_` counterpart. Only these are listed: the six-sided
     * `*_wood` / `*_hyphae` variants are craftable from their stripped log, so the recipe
     * extractor already covers them and they are not circular in the graph.
     */
    private val STRIPPABLE = listOf(
        "oak_log", "birch_log", "spruce_log", "jungle_log", "acacia_log", "dark_oak_log",
        "mangrove_log", "cherry_log", "pale_oak_log",
        "crimson_stem", "warped_stem",
        "bamboo_block",
    )

    /**
     * Crops: plant one, wait, harvest (MCO-492).
     *
     * Nothing in Mojang's data grows anything. A crop's block loot table is the only route to
     * it, and it names the crop itself — `blocks/wheat.json` produces `wheat` — so the graph's
     * whole answer to "how do I get wheat" is "break wheat". A consumer that discounts circular
     * self-block loot then prices the most farmed item in the game through a shipwreck supply
     * chest, and `bread` follows it into a village temple.
     *
     * **These consume nothing**, which is the same rule the filled buckets above already state:
     * every crop in this list returns at least its planting stock on harvest — wheat drops seeds,
     * a carrot yields 2–5 carrots, a sugar cane or bamboo or berry bush regrows from its base,
     * a melon or pumpkin stem keeps producing. One starting unit therefore serves an arbitrary
     * quantity, so requiring one per unit would over-count the input by the entire harvest. It
     * would also make the self-seeding half of the family (`carrot`, `potato`, `sugar_cane`,
     * `bamboo`, `cocoa_beans`, `nether_wart`, `sweet_berries`, `kelp`, `cactus`, whose seed *is*
     * the crop) a pure self-cycle, which the selector rejects structurally — the fix would do
     * nothing at all for nine of the thirteen.
     *
     * **Growth time is deliberately not represented**, and that is the honest limit of this
     * entry rather than an oversight. The cost model prices a source as minutes *per unit*, and
     * growth is not per-unit: a field of 64 wheat ripens in the same wall-clock time as one
     * plant, so the marginal cost of the 64th is the harvest swing, not another growth cycle.
     * Encoding "one Minecraft day" as per-unit effort would read as 64 days for a stack and push
     * the planner straight back to the chest it just came out of — a worse answer arrived at by
     * a more elaborate route. The shape growth actually needs is a fixed setup cost plus a
     * throughput, which is a cost-model change (a farm is a *project*, and the app already has
     * farm-as-project), not a number that can be invented here. Until then these carry
     * [SourceType.MechanicTypes.IN_WORLD_TRANSFORM]'s ordinary per-attempt effort, which reads
     * as "harvesting is about as quick as breaking a block" — true, and the part the data can
     * support.
     *
     * `wheat_seeds` and `beetroot_seeds` are not listed: they already have a non-circular route
     * (breaking grass, and the crop's own loot table, which names a different item than its
     * file), so they are not part of the defect.
     */
    private val GROWN_CROPS = listOf(
        "wheat", "carrot", "potato", "beetroot",
        "melon", "pumpkin", "sugar_cane", "bamboo",
        "cocoa_beans", "nether_wart", "sweet_berries", "kelp",
        // Cactus is not in MCO-492's list but is the identical shape — planted, grown, and
        // sourced in the graph only by breaking itself. Called out so it is a one-line revert.
        "cactus",
    )

    /**
     * @param itemIds the version's item registry ([ExtractionContext.itemIds]). Entries naming
     *   an id outside it are dropped, so each version only gets sources it can actually use.
     * @param version from [BlockTransformers.FIRST_VERSION] on, the tool transforms come from the
     *   jar instead, and are dropped here.
     */
    fun all(itemIds: Set<String>, version: MinecraftVersion.Release): List<ResourceSource> {
        val toolTransformsAreData = version >= BlockTransformers.FIRST_VERSION
        return allUnfiltered().filter { source ->
            !(toolTransformsAreData && isToolTransform(source.filename)) &&
                (source.producedItems + source.requiredItems).all { (id, _) -> id.id in itemIds }
        }
    }

    /** Every entry, before version filtering. Visible for tests. */
    internal fun allUnfiltered(): List<ResourceSource> = buildList {
        // The wither drops a nether star — no normal loot table.
        add(
            source(
                "synthetic/wither.json", SourceType.LootTypes.ENTITY,
                produces = item("minecraft:nether_star") to ResourceQuantity.ExpectedYield(1.0)
            )
        )

        // Bees: shear a full beehive for honeycomb, or bottle it for a honey bottle.
        add(source("synthetic/beehive_shear.json", SourceType.LootTypes.SHEARING, produces = produce("minecraft:honeycomb", 3)))
        add(
            source(
                "synthetic/beehive_bottle.json", SourceType.LootTypes.BLOCK_INTERACT,
                produces = produce("minecraft:honey_bottle"),
                requires = listOf(require("minecraft:glass_bottle")),
            )
        )

        // Water: fill a bucket from a world source, or break naturally-occurring ice (it melts
        // to water when broken without silk touch). Lava: fill a bucket from a world source.
        add(source("synthetic/water.json", SourceType.MechanicTypes.COLLECT, produces = produce("minecraft:water")))
        add(source("synthetic/ice.json", SourceType.LootTypes.BLOCK, produces = produce("minecraft:water")))
        add(source("synthetic/lava.json", SourceType.MechanicTypes.COLLECT, produces = produce("minecraft:lava")))

        // The *filled bucket items*, which is what a schematic's material list actually names —
        // distinct from the fluid ids above. Without these, `lava_bucket` had no source at all
        // and `water_bucket`'s best path was chest loot from a trial chamber.
        //
        // No `bucket` requirement, deliberately: placing the fluid returns the empty bucket, so
        // one bucket serves an arbitrary number of placements. Requiring one per filled bucket
        // would over-count iron enormously on any build with water. Same "tools are not
        // materials" rule the design doc applies to shears and axes.
        add(source("synthetic/water_bucket.json", SourceType.MechanicTypes.COLLECT, produces = produce("minecraft:water_bucket")))
        add(source("synthetic/lava_bucket.json", SourceType.MechanicTypes.COLLECT, produces = produce("minecraft:lava_bucket")))
        add(source("synthetic/powder_snow_bucket.json", SourceType.MechanicTypes.COLLECT, produces = produce("minecraft:powder_snow_bucket")))

        // The *placed* powder snow block, which is what a schematic names — distinct from the
        // bucket item above, and until now sourceless, so any build containing it reported
        // "no feasible source found" (MCO-467). Pour the bucket out; the bucket empties rather
        // than being consumed, so it is the input and nothing else is.
        add(
            source(
                "synthetic/powder_snow.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:powder_snow"),
                requires = listOf(require("minecraft:powder_snow_bucket")),
            )
        )

        // Water bottle: use a glass bottle on any water. Every brew starts from one, and the data's
        // only routes were a 1-in-50 barter and a 1-in-100 fishing catch (MCO-568). Unlike a
        // bucket, the bottle *is* consumed: it becomes the potion, and drinking or throwing that
        // does not hand it back to the plan. Filtered out of every version without the variant
        // ids (MCO-444) by [all].
        add(
            source(
                "synthetic/water_bottle.json", SourceType.MechanicTypes.COLLECT,
                produces = produce(ItemVariant.potion(ItemVariant.POTION, "water")),
                requires = listOf(require("minecraft:glass_bottle")),
            )
        )

        // Nether portal blocks: light an obsidian frame. The frame's obsidian is placed blocks
        // in its own right and the schematic already counts it; the portal blocks themselves
        // consume nothing, and flint and steel is a tool. So this genuinely requires no
        // material — same "tools are not materials" rule as the bucket. Without it, 54 portal
        // blocks on the YAMS import read as unobtainable.
        add(
            source(
                "synthetic/nether_portal.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:nether_portal"),
            )
        )

        // Strip a log with an axe. Until now the only source for every `stripped_*` was breaking
        // one — perfectly circular advice. The axe is a tool, so the log is the only input.
        STRIPPABLE.forEach { base ->
            add(
                source(
                    "synthetic/stripped_$base.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                    produces = produce("minecraft:stripped_$base"),
                    requires = listOf(require("minecraft:$base")),
                )
            )
        }

        // Use a water bottle on dirt. The bottle empties rather than being consumed, so — like
        // the bucket above — it is a tool, and dirt is the only material.
        add(
            source(
                "synthetic/mud.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:mud"),
                requires = listOf(require("minecraft:dirt")),
            )
        )

        // Shovel on dirt/grass, hoe on dirt. Both are ordinary build blocks that had no source
        // at all — they are code-defined interactions, absent from recipe and loot JSON alike.
        add(
            source(
                "synthetic/dirt_path.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:dirt_path"),
                requires = listOf(require("minecraft:dirt")),
            )
        )
        add(
            source(
                "synthetic/farmland.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:farmland"),
                requires = listOf(require("minecraft:dirt")),
            )
        )

        // Obsidian: pour a water bucket onto still lava and mine what forms (MCO-495). Without
        // this, the graph's only routes are finding it and breaking an *ender chest*, which
        // drops eight — and an ender chest is made of obsidian and never generates naturally,
        // so that route is circular in fact while looking like ordinary block loot in the data.
        //
        // The bucket is the input and the lava is not: the lava is the world's, and the bucket
        // comes back empty, so one serves an arbitrary number of pours. That is the same rule
        // the filled buckets and `powder_snow` above already carry, and the same one mc-web's
        // `FLUID_PLACEMENTS` states at the import door — what you carry is the bucket, not the
        // litre.
        //
        // Deliberately obsidian alone. Cobblestone, stone and basalt form the same way in
        // principle, but for each of those you either build a farm — which is a project, and
        // farm supply already covers it — or simply mine the ordinary block. Obsidian is the
        // only one where the in-world interaction is genuinely how it is got.
        add(
            source(
                "synthetic/obsidian.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:obsidian"),
                requires = listOf(require("minecraft:water_bucket")),
            )
        )

        // Brittle ice (26.4): "any water block that borders the Blue Ice block horizontally will
        // turn into Brittle Ice" (26.4 snapshot 4). The data's only route is its own block loot,
        // Silk Touch only, so without this the plan was an Ice Cave trip with a Silk Touch pickaxe
        // — MCO-712.
        //
        // Obsidian's shape: the water becomes the block, so the bucket is the input. Two things
        // are deliberately not charged, both by the "tools are not materials" rule above:
        //  - the blue ice. It stays where it is and turns every water block beside it, so it is
        //    a catalyst. Charging one per brittle ice would over-count by the whole build, and
        //    the model has no fixed setup cost to put a single one in.
        //  - Silk Touch. Brittle ice drops itself to nothing else, so this assumes the block is
        //    formed where it is used. Moving it needs the same Silk Touch the ice cave route
        //    does, as obsidian needs a diamond pickaxe and is not charged one either.
        // Filtered out of every version without `brittle_ice` by [all].
        add(
            source(
                "synthetic/brittle_ice.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                produces = produce("minecraft:brittle_ice"),
                requires = listOf(require("minecraft:water_bucket")),
            )
        )

        // Plant it and wait. See [GROWN_CROPS] for why these consume nothing and why growth
        // time is not priced here.
        GROWN_CROPS.forEach { crop ->
            add(
                source(
                    "synthetic/grow_$crop.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                    produces = produce("minecraft:$crop"),
                )
            )
        }

        // Right-click an animal and take something off it (MCO-497). `ENTITY_INTERACT` has been
        // in the effort table since it was written, priced at 0.3 minutes and marked "inert:
        // no such sources in 1.21.4" — inert because nothing produced any, not because the
        // mechanic does not matter.
        //
        // Milking is the one that bit. `milk_bucket` had **exactly one** source in the graph, a
        // trial-chamber supply chest, so milk cost 113 minutes a bucket and `cake` — which needs
        // three — was planned as a raid on a trial chamber. Everything downstream of milk
        // inherited it.
        //
        // **The bucket is not charged**, which is a deliberate choice and the same one the
        // filled buckets above already make: `synthetic/water_bucket.json` is a Collect with no
        // ingredients, because what you carry is the bucket and it comes back empty. Milk is
        // the case where that matters most — a cake hands all three buckets straight back, so
        // charging three buckets' worth of iron would be wrong by nine ingots. Recipe
        // *remainders* are still not modelled anywhere in the graph; not charging the tool is
        // how the two ends of that gap stay consistent rather than compounding.
        //
        // The other two change no selection today — mushroom stew and suspicious stew already
        // craft for less than a mooshroom costs to find — and are here because the issue asked
        // for the family enumerated rather than discovered one absurd plan at a time.
        add(
            source(
                "synthetic/milk_cow.json", SourceType.LootTypes.ENTITY_INTERACT,
                produces = produce("minecraft:milk_bucket"),
            )
        )
        add(
            source(
                "synthetic/mooshroom_stew.json", SourceType.LootTypes.ENTITY_INTERACT,
                produces = produce("minecraft:mushroom_stew"),
                requires = listOf(require("minecraft:bowl")),
            )
        )
        add(
            source(
                "synthetic/mooshroom_suspicious_stew.json", SourceType.LootTypes.ENTITY_INTERACT,
                produces = produce("minecraft:suspicious_stew"),
                requires = listOf(require("minecraft:bowl")),
            )
        )

        // Catch a mob in a water bucket (MCO-853). On 26.4 `cod_bucket` came only from a
        // fisherman, `pufferfish_bucket` and `tropical_fish_bucket` only from the wandering
        // trader, and `salmon_bucket`, `axolotl_bucket` and `tadpole_bucket` from nothing at all
        // — and in 1.x, which ingests no trades, none of the six had a source at all.
        //
        // **The water bucket is spent**, unlike milking's: it leaves holding the mob and does not
        // come back empty. Charging it costs nothing in iron either way, because
        // `synthetic/water_bucket.json` is a free Collect — the bucket itself is not charged,
        // as above.
        //
        // The filename is `bucket_<mob>`, and the mob is how the cost model finds the trip to
        // where it lives (`EffortTable.tripOf`). Filtered by [all] from versions without the mob.
        BUCKETABLE_MOBS.forEach { mob ->
            add(
                source(
                    "synthetic/bucket_$mob.json", SourceType.LootTypes.ENTITY_INTERACT,
                    produces = produce("minecraft:${mob}_bucket"),
                    requires = listOf(require("minecraft:water_bucket")),
                )
            )
        }

        // Concrete: place the matching powder next to water to harden it.
        DYE_COLORS.forEach { color ->
            add(
                source(
                    "synthetic/${color}_concrete.json", SourceType.MechanicTypes.IN_WORLD_TRANSFORM,
                    produces = produce("minecraft:${color}_concrete"),
                    requires = listOf(require("minecraft:${color}_concrete_powder")),
                )
            )
        }
    }

    private fun item(id: String) = Item(id, "")
    private fun produce(id: String, count: Int = 1): Pair<Item, ResourceQuantity> = item(id) to ResourceQuantity.ItemQuantity(count)
    private fun require(id: String, count: Int = 1): Pair<Item, ResourceQuantity> = item(id) to ResourceQuantity.ItemQuantity(count)

    private fun source(
        filename: String,
        type: SourceType,
        produces: Pair<Item, ResourceQuantity>,
        requires: List<Pair<Item, ResourceQuantity>> = emptyList(),
    ) = ResourceSource(type = type, filename = filename, requiredItems = requires, producedItems = listOf(produces))
}
