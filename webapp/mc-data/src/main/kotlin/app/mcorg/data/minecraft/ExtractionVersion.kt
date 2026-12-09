package app.mcorg.data.minecraft

/**
 * Monotonic version of the data-extraction *output*. Bump [CURRENT] whenever a change to
 * extraction — new or changed synthetic sources, recipe/loot parsers, item/tag mapping —
 * would produce different `ServerData` for the **same** Mojang server jar.
 *
 * Ingestion records the value it ran under (`minecraft_version_ingestion.extraction_version`)
 * and re-ingests any version whose stored value is older than [CURRENT], so a bump triggers
 * exactly one automatic, self-resetting re-ingest per version — no env flag to flip, no stale
 * re-runs. The server-jar SHA check independently re-ingests when Mojang changes the jar.
 *
 * History:
 *  - 1: synthetic obtain-sources (water/honey/concrete/nether star), wall + crop import
 *       mapping, and shaped/shapeless/simple alternative ingredients — from the
 *       gathering-planner review (2026-06).
 *  - 2: drop infested blocks' `minecraft:block` loot tables (infested_stone,
 *       infested_cobblestone, infested_stone_bricks, infested_mossy/cracked/chiseled_stone_bricks,
 *       infested_deepslate) — their base-block Silk Touch drop is a phantom overridden by
 *       InfestedBlock's code-level destroy handling and was winning over crafting as a fake
 *       raw-gather source (MCO-248, 2026-07).
 *  - 3: synthetic sources for the circular and missing acquisitions found by the
 *       `circular`/`unobtainable` score diagnostics — axe-stripping (12 logs/stems), mud,
 *       dirt_path, farmland, and the filled bucket *items* (water/lava/powder snow, the last
 *       two of which had no source at all). Synthetic sources are now filtered against the
 *       version's item registry, so older versions no longer receive entries for items they
 *       don't have (2026-08).
 *  - 4: prune the lang-derived item registry of legacy ids whose replacement is present
 *       (chain/iron_chain, grass/short_grass, scute/turtle_scute, sign/oak_sign) and of
 *       family-label keys that were never items (smithing_template, harness, set_spawn).
 *       Mojang keeps the old lang key after a rename, so both spellings looked like registry
 *       entries while only the new one is ever produced — MCO-313 (2026-08).
 *  - 5: synthetic sources for the two placed blocks a schematic can name that no data file
 *       describes — `powder_snow` (pour the bucket) and `nether_portal` (light the frame,
 *       which costs no material of its own). Both reported "no feasible source found" on the
 *       YAMS import; `nether_portal` at 54 blocks was the larger of the two — MCO-467 (2026-09).
 *  - 6: a recipe's inline alternative list now reuses the vanilla tag that already has exactly
 *       those members instead of minting a second `#mcorg:choice/…` name for it. At 1.21.4 that
 *       folds torch/soul_torch/fire_charge onto `#minecraft:coals` and TNT onto
 *       `#minecraft:smelts_to_glass`, so the plan stops asking "coal or charcoal" twice under
 *       two names — MCO-486 (2026-09).
 *  - 7: a loot table that another table rolls as part of a pool is no longer stored as a source
 *       of its own. Its numbers are conditional on the parent selecting it, so
 *       `gameplay/fishing/treasure.json` read as 1-in-6 per cast for a nautilus shell where the
 *       composed truth already in `gameplay/fishing.json` is 0.0083 — a 20x overstatement to
 *       any consumer taking the best source per item — MCO-491 (2026-09).
 *
 *       Also at 7, sharing the bump and the one re-ingest it triggers: synthetic "plant it and
 *       wait" sources for the thirteen grown crops. Nothing in Mojang's data grows anything, so
 *       a crop's only route was breaking its own block — which is why wheat, the most farmed
 *       item in the game, and bread after it were being planned through chest loot — MCO-492
 *       (2026-09).
 *
 *       And a synthetic in-world source for `obsidian`: pour a water bucket onto still lava.
 *       Its only routes were finding it and breaking an *ender chest*, which drops eight and is
 *       itself made of obsidian — circular in fact, ordinary block loot in the data — MCO-495
 *       (2026-09).
 *  - 8: tag ids are keyed by their path below `tags/item|block/` rather than by base filename,
 *       so `enchantable/foot_armor` stops overwriting `foot_armor` (and, since it references it,
 *       stops leaving a tag whose only member is itself). No stored tag changes id — the 34 ids
 *       that move are behavioural tags no source references — but the canonicaliser's view of
 *       the registry does, so a recipe's inline alternative list can now fold onto a vanilla tag
 *       whose members were previously unreadable — MCO-488 (2026-09).
 *
 *       Also at 8, sharing the bump and the one re-ingest it triggers: a tag is named by the
 *       members it asks you to choose between, not by its id. "Smelts To Glass" names what Mojang
 *       uses the tag for and neither of the two blocks the user is picking between; it reads "Red
 *       Sand or Sand" now, as do its neighbours ("Soul Fire Base Blocks", "Coals"). Folding a
 *       synthetic set onto a vanilla id at 6 dragged the vanilla name along with it, which is what
 *       surfaced this — MCO-489 (2026-09).
 *  - 9: right-click-an-animal sources (MCO-497). `milk_bucket` had exactly one source in the
 *       whole graph — a trial-chamber supply chest — so milk priced at 113 minutes a bucket and
 *       `cake`, which needs three, was planned as a raid on a trial chamber. `ENTITY_INTERACT`
 *       had been in the effort table since it was written, marked inert because nothing produced
 *       any such source. Mushroom stew and suspicious stew from a mooshroom come along for the
 *       family; neither changes a selection, since both already craft for less.
 *  - 10: each catalog id's default stack size, and whether it is an item at all, from Mojang's data
 *       generator run on the server jar (MCO-706). `minecraft_items.max_stack_size` and `is_item`
 *       were added empty; the bump fills them. 1.18–1.20.4 have no item components, so their stack
 *       sizes come from the committed table `stack-sizes/1.18-1.20.4.tsv`. On 1.21.11, 163 of the
 *       1,668 catalog ids are blocks with no item form (wall signs, crop blocks, candle cakes) and
 *       become `is_item = false`.
 *  - 11: from 26.3, axe-stripping, hoe-tilling and shovel-flattening come from the jar's
 *       `data/minecraft/block_transformer/` (axe, hoe, shovel) instead of `SyntheticSources`, which
 *       keeps them for 26.2 and earlier (MCO-711). The data adds what the hardcoded list lacked:
 *       the `*_wood`/`*_hyphae` strips, poplar, farmland from grass and from a path, paths from
 *       podzol/mycelium/coarse and rooted dirt, dirt from coarse dirt, and rooted dirt to dirt with
 *       its hanging roots (the `till/rooted_dirt` loot table folds into that transform rather than
 *       standing alone). Scrape and wax-off are skipped (MCO-314), and 26.4's `honeycomb.json` is
 *       never read.
 *  - 12: a synthetic in-world source for 26.4's `brittle_ice`: water bordering blue ice turns into
 *       it. The data's only route is its own block loot, Silk Touch only, which sent the plan to an
 *       Ice Cave with a Silk Touch pickaxe. The water bucket is the input and the blue ice is a
 *       catalyst. Versions without the item drop the entry, so only 26.4's output changes, but every
 *       version re-ingests once, as with any bump — MCO-712
 *       (2026-12).
 *  - 13: loot conditions are read (MCO-647). Every chance-gated drop was stored as certain: a
 *       wither skeleton skull per kill instead of one in forty, an apple from every leaf instead
 *       of one in two hundred. Conditions are now evaluated for a baseline player (right tool, no
 *       Silk Touch or shears, Fortune and Looting 0), and rolls multiply the yield. A drop the
 *       baseline player misses for want of a choice — Silk Touch, shears, farming the right
 *       variant or size of mob — is stored at what that choice yields; one that needs a
 *       circumstance (a skeleton's kill, lightning, a biome) is stored as an unknown yield,
 *       flagged `yield_unknown` so it no longer reads as a count of one (MCO-651).
 *       `alternatives` takes the first child that passes instead of always the last; `apply_bonus`
 *       and `binomial` are read; a count range below zero is clamped as the game draws it (a
 *       spider's eye is 1/3, not unknown); a conditional `set_count` applies by per-property
 *       block-state rules (a mature crop, a single slab); and pool- and table-level modifiers are
 *       applied, which they never were (sweet berries 2.5 per bush, not 1)
 *       (2026-12).
 *  - 14: item variants (MCO-444). Every potion, splash and lingering potion, tipped arrow and
 *       enchanted book is its own item (`minecraft:splash_potion/oozing`,
 *       `minecraft:enchanted_book/sharpness/5`), named from the lang file. Loot `set_potion`,
 *       trades' `given_item_modifiers` (26.3: `given_item_modifier`) and `potion_contents` wants
 *       name the variant; `enchant_randomly` and `set_random_potion` spread the yield over every
 *       variant they can roll. A chest's enchanted `minecraft:book` is stored as the enchanted book
 *       it is, not as a plain book, and the tipped-arrow imbue recipe is one recipe per potion.
 *       Reads two new tag folders, `tags/enchantment` (1.21+) and `tags/potion` (26.1+)
 *       (2026-12).
 *  - 15: brewing (MCO-568). 26.3's `minecraft:brewing` recipes, ignored until now, are read as one
 *       potion variant turning into another: one brew is three bottles and one reagent in, three
 *       bottles out, and fuel is not charged. Gunpowder (splash) and dragon's breath (lingering)
 *       come with them, since those recipes change the base item too. A synthetic source fills a
 *       glass bottle with water (`synthetic/water_bottle.json`), which every version with potion
 *       variants gains. Before 26.3 brewing is game code, so those versions get the water bottle
 *       and no brewing (2026-12).
 *  - 16: catching a mob in a water bucket (MCO-853). `synthetic/bucket_<mob>.json` for cod, salmon,
 *       pufferfish, tropical fish, axolotl and tadpole, each an entity interaction that spends a
 *       water bucket. On 26.4 three of the six came only from trades and three from nothing; on
 *       1.21.11, which ingests no trades, all six had no source (2026-12).
 */
object ExtractionVersion {
    const val CURRENT = 16
}
