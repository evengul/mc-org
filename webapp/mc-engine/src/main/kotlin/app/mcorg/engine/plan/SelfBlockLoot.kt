package app.mcorg.engine.plan

import app.mcorg.domain.model.minecraft.MinecraftId
import app.mcorg.domain.model.minecraft.PlacedForm
import app.mcorg.domain.model.minecraft.PlacedForms
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.engine.model.SourceNode

/**
 * Is breaking this block just re-collecting something you placed?
 *
 * Breaking a block that *is* the item (`blocks/beacon.json` for `minecraft:beacon`) only recovers
 * something already put down — never a natural acquisition. Mining a *different* block that drops
 * the item (diamond ore for diamonds) does not match.
 *
 * ## Why this has its own file
 *
 * It lived on `SelectionScorer`, and MCO-490's audit of that class turned on telling two things
 * apart: tuning, which the cost model replaces, and **knowledge about the game, which it does
 * not**. This is the knowledge. It was established by the sketch failing without it — costing
 * self-block loot as circular *unconditionally* priced `acacia_log` at 25.7 minutes and lost it
 * to a chest, because breaking an acacia log is how you get one. Restoring the gate moved
 * agreement 77.6% → 84.5% and removed all 121 items the model had wrongly called unreachable.
 *
 * So when the scorer was deleted this had to survive it, and living on a class named for a
 * scoring model was always the wrong address: [PlanSelector.acquirable] and [UnitCostModel]
 * both ask this question, and neither is scoring anything when it does.
 *
 * Note this is only half the rule. The other half is [hasAnotherWay]: a self-block-loot source is
 * disqualified **only when the item can be had some other way**. Without that condition an acacia
 * log has no source at all. This function answers "is it re-collection"; [hasAnotherWay] answers
 * "is there another way", and [isRecollection] puts the two together.
 */
internal fun isSelfBlockLoot(item: MinecraftId, source: SourceNode): Boolean {
    if (source.sourceType != ResourceSource.SourceType.LootTypes.BLOCK) return false
    val stem = source.filename.substringAfterLast('/').substringBeforeLast('.')

    // Asked before anything else, because everything below is a question about *crafting* and
    // this is the question about the *world* (MCO-527). If world generation makes the ground out
    // of this block, breaking it is mining and cannot be re-collection, whatever its name or its
    // recipe say.
    //
    // Without this the gate decided by asking "does it have a recipe", which is right for a
    // beacon and wrong for terracotta — a badlands is made of the stuff, and smelting clay is a
    // way to make it rather than evidence that finding it is cheating. The result was that
    // mining terracotta was removed as an option entirely, so "should I mine a badlands or trade
    // with a mason" was a comparison the model could not hold.
    //
    // Most terrain escaped by luck rather than by rule before this, which is why the bug looked
    // rare: `sand`, `gravel` and `dirt` have no recipe so the gate never fired on them, and
    // `snow_block`'s loot table is `blocks/snow.json` so its stem did not match. Terracotta had
    // both a matching stem and a recipe, and was caught.
    //
    // Structure-only blocks are deliberately *not* covered — see [NaturalBlocks]. A bookshelf is
    // findable in a mansion, not natural, and "go and find one" is priced elsewhere.
    if (NaturalBlocks.isNatural("minecraft:$stem")) return false

    // A pot holds only what a player put in it, so everything a potted plant drops — the plant
    // and the pot — is something they already had (MCO-564). Asked by prefix rather than listed
    // in `PlacedForms`, because there are 37 of them and the import door reads that table as
    // "one block, one item", which a potted plant is not. `Renewability` already treats the
    // family the same way.
    //
    // Without this, `blocks/potted_wither_rose.json` was a natural acquisition — its stem is not
    // the item's name — and a wither rose cost three seconds.
    if (isPottedPlant(source)) return true

    // A block is not always named after the item you placed to make it: you put down
    // `minecraft:redstone` and the world holds `minecraft:redstone_wire`. Comparing names caught
    // `blocks/beacon.json` and missed that one, so the planner offered "break placed redstone
    // dust" as a way to obtain redstone dust. `PlacedForms` is the curated record of which pairs
    // are actually circular, and **it wins**: a crop yields more than was planted, and farmland
    // needs a hoe standing between the dirt and the block, so neither is re-collection.
    //
    // Asking it *first* is the fix in MCO-501. This used to compare names before consulting the
    // table, so a pair the table had an opinion about never reached it when the two names
    // happened to match — and the table lists mostly pairs whose names differ, because those are
    // the ones a name comparison misses. The result was that the table silently governed only
    // half of its own subject: harvesting carrots scored 100 and harvesting wheat scored -100, on
    // nothing but Mojang pluralising one block id. Nine items were demoted and five escaped, from
    // one family.
    PlacedForms.relationOf("minecraft:$stem", item.id)?.let {
        return it == PlacedForm.Relation.REVERSIBLE
    }

    // Silence from the table is not "not circular" — it lists exceptions, and the ordinary case
    // genuinely is that placed `minecraft:beacon` is the beacon you carried. So the name match
    // stays, as the fallback it should always have been.
    return stem == item.id.substringAfterLast(':')
}

/**
 * Is [source] re-collection that cannot ground a chain for [item]? The whole rule, for both
 * callers ([UnitCostModel] prices it, [PlanSelector] asks whether a chain can be completed), so
 * they cannot drift into disagreeing about what is possible.
 *
 * [isSelfBlockLoot] says the block is the item put down. That disqualifies the source only when
 * the item [hasAnotherWay], because without one breaking the block may be the only way to get it
 * — an acacia log. A pot is the exception that needs no sibling: every potted plant's plant has
 * its own loot table beside it, so ruling the pot out loses no route, and leaving it to the
 * sibling rule let it win a wither rose at the price of one block break (MCO-564).
 */
internal fun isRecollection(item: MinecraftId, source: SourceNode, hasAnotherWay: Boolean): Boolean =
    isSelfBlockLoot(item, source) && (hasAnotherWay || isPottedPlant(source))

/**
 * Can [item] be had through any of its [sources] that is not re-collecting its own placed block?
 *
 * Any other source counts — a recipe, an in-world transform, a different block's loot, a mob, a
 * chest, a trade. This asked only about recipes and transforms ("is there a constructive
 * sibling") until MCO-841/842, and the narrower question let breaking a placed block win every
 * time the real route was a drop: a sapling has no recipe, so "break the sapling you planted"
 * at one swing beat breaking leaves at one sapling in twenty, and a wither skeleton skull at one
 * swing beat forty kills in a fortress. Whether the other way is *cheaper* is not this question:
 * re-collection is priced as the item plus the swing ([UnitCostModel]), so it can never beat
 * whatever the item costs, and an item whose only other way is unreachable stays unreachable
 * rather than being handed out for free.
 *
 * Natural blocks never get here ([NaturalBlocks] answers inside [isSelfBlockLoot] first), which is
 * why widening this does not repeat the acacia-log failure.
 */
internal fun hasAnotherWay(item: MinecraftId, sources: Collection<SourceNode>): Boolean =
    sources.any { !isSelfBlockLoot(item, it) }

/** A potted plant's loot table: `blocks/potted_*.json`. */
internal fun isPottedPlant(source: SourceNode): Boolean =
    source.sourceType == ResourceSource.SourceType.LootTypes.BLOCK &&
        isPottedBlock(source.filename.substringAfterLast('/'))

/**
 * Is this block a plant in a pot? The one definition of the family, read by the cost model and by
 * `Renewability`, which both treat everything a pot drops as something a player put there.
 */
internal fun isPottedBlock(block: String): Boolean =
    block.substringAfter(':').startsWith("potted_")
