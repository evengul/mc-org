package app.mcorg.engine.plan

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.domain.model.minecraft.MinecraftId
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.domain.services.ItemSourceGraphBuilder
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Curated selection suite: for Minecraft items where a knowledgeable player has
 * a clear "best" acquisition path, pin the expectation that the planner selects
 * it. Fixtures run the real pipeline (ResourceSource ->
 * ItemSourceGraphBuilder -> GatheringPlanner) with realistic source types,
 * quantities, and loot-table filenames (block loot = "blocks/<block>.json",
 * entity loot = "entities/<mob>.json").
 *
 * See documentation/work-documents/fable-mc-engine-scoring-audit.md for the
 * factor-by-factor analysis behind each expectation.
 */
class CuratedSelectionTest {

    // ── fixture helpers ─────────────────────────────────────────────────────

    private fun item(id: String): Item = Item(id, id.substringAfterLast(':'))

    private fun recipe(
        filename: String,
        inputs: List<Pair<MinecraftId, Int>>,
        output: Pair<String, Int>,
        type: ResourceSource.SourceType = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPED
    ) = ResourceSource(
        type = type,
        filename = filename,
        requiredItems = inputs.map { (input, qty) -> input to ResourceQuantity.ItemQuantity(qty) },
        producedItems = listOf(item(output.first) to ResourceQuantity.ItemQuantity(output.second))
    )

    private fun blockLoot(
        blockName: String,
        produces: String,
        quantity: Int = 1,
        expectedYield: Double? = null
    ) = ResourceSource(
        type = ResourceSource.SourceType.LootTypes.BLOCK,
        filename = "blocks/$blockName.json",
        producedItems = listOf(
            item(produces) to (expectedYield?.let { ResourceQuantity.ExpectedYield(it) }
                ?: ResourceQuantity.ItemQuantity(quantity))
        )
    )

    private fun entityLoot(
        entityName: String,
        produces: String,
        quantity: Int = 1,
        expectedYield: Double? = null
    ) = ResourceSource(
        type = ResourceSource.SourceType.LootTypes.ENTITY,
        filename = "entities/$entityName.json",
        producedItems = listOf(
            item(produces) to (expectedYield?.let { ResourceQuantity.ExpectedYield(it) }
                ?: ResourceQuantity.ItemQuantity(quantity))
        )
    )

    private fun chestLoot(
        path: String,
        produces: String,
        quantity: Int = 1,
        expectedYield: Double? = null
    ) = ResourceSource(
        type = ResourceSource.SourceType.LootTypes.CHEST,
        filename = "chests/$path.json",
        producedItems = listOf(
            item(produces) to (expectedYield?.let { ResourceQuantity.ExpectedYield(it) }
                ?: ResourceQuantity.ItemQuantity(quantity))
        )
    )

    private fun graphOf(sources: List<ResourceSource>) =
        ItemSourceGraphBuilder.buildFromResourceSources(sources)

    private fun plan(
        sources: List<ResourceSource>,
        target: String,
        amount: Long = 10,
        supplied: Map<String, SupplySource> = emptyMap()
    ): GatheringPlan {
        val graph = graphOf(sources)
        return GatheringPlanner.plan(graph, listOf(PlanTarget(item(target), amount)), supplied)
    }

    private fun GatheringPlan.sourceKeyOf(itemId: String): String? = nodes.getValue(itemId).source?.getKey()

    // ── reusable chains ─────────────────────────────────────────────────────

    /** oak_log (mined) -> oak_planks (crafted, 1 log -> 4 planks); placed planks drop themselves. */
    private val plankChain = listOf(
        recipe(
            "oak_planks.json",
            inputs = listOf(item("minecraft:oak_log") to 1),
            output = "minecraft:oak_planks" to 4,
            type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
        ),
        blockLoot("oak_log", "minecraft:oak_log"),
        blockLoot("oak_planks", "minecraft:oak_planks")
    )

    /**
     * stick crafted from planks (2 -> 4); witches drop sticks; **and so do leaves**.
     *
     * The leaf source was missing until 2026-09-02, and its absence hid a real result: in
     * ingested 1.21.4 data twelve leaf blocks drop sticks with no recorded expected yield, so
     * they score a flat 100 — exactly what crafting scores once its efficiency bonus and
     * penalties net out. `stick`, the most common intermediate in the game, is a **zero-margin
     * tie** in production, decided only by the recipe-first tie-break. Without a leaf source
     * here the suite could not see that, and any future change worth one point would silently
     * turn "craft sticks" into "go break leaves".
     */
    private val stickChain = plankChain + listOf(
        recipe(
            "stick.json",
            inputs = listOf(item("minecraft:oak_planks") to 2),
            output = "minecraft:stick" to 4
        ),
        entityLoot("witch", "minecraft:stick"),
        blockLoot("oak_leaves", "minecraft:stick")
    )

    /**
     * The 16-option "smelt any iron equipment into a nugget" tag. Real ingested data
     * has this, and it is what makes the nugget route *non*-circular: without it
     * iron_nugget is only ever crafted from an ingot, the selector rejects
     * iron_ingot_from_nuggets structurally, and the smelting expectations below pass
     * for the wrong reason. See MCO-317.
     *
     * Two members stand in for the real tag's 16, and **at least one of them must have a
     * source of its own**. Until 2026-09-02 neither did: `chainmail_boots` and `iron_pickaxe`
     * appeared only in this declaration, so the tag was a dead end here while being a live
     * two-step chain in production. The comment that used to sit in this spot — "membership
     * does not affect scoring, a tag is one requirement at depth 0 regardless" — was true of
     * the fixture and false of the graph, which is the definition of a test passing for the
     * wrong reason.
     */
    private val ironEquipmentTag = MinecraftTag(
        "minecraft:smelts_to_iron_nugget", "Smelts To Iron Nugget",
        listOf(item("minecraft:chainmail_boots"), item("minecraft:iron_pickaxe"))
    )

    /**
     * iron_ingot with the realistic source set minus entity loot: smelting and
     * blasting raw iron, unpacking an iron block, crafting from nuggets (both
     * circular — block and nuggets are crafted from ingots), and chest loot.
     */
    private val ironChain = listOf(
        recipe(
            "iron_ingot_from_smelting.json",
            inputs = listOf(item("minecraft:raw_iron") to 1),
            output = "minecraft:iron_ingot" to 1,
            type = ResourceSource.SourceType.RecipeTypes.SMELTING
        ),
        recipe(
            "iron_ingot_from_blasting.json",
            inputs = listOf(item("minecraft:raw_iron") to 1),
            output = "minecraft:iron_ingot" to 1,
            type = ResourceSource.SourceType.RecipeTypes.BLASTING
        ),
        recipe(
            "iron_ingot_from_iron_block.json",
            inputs = listOf(item("minecraft:iron_block") to 1),
            output = "minecraft:iron_ingot" to 9
        ),
        recipe(
            "iron_ingot_from_nuggets.json",
            inputs = listOf(item("minecraft:iron_nugget") to 9),
            output = "minecraft:iron_ingot" to 1
        ),
        chestLoot("stronghold_corridor", "minecraft:iron_ingot"),
        recipe(
            "iron_block.json",
            inputs = listOf(item("minecraft:iron_ingot") to 9),
            output = "minecraft:iron_block" to 1
        ),
        blockLoot("iron_block", "minecraft:iron_block"),
        recipe(
            "iron_nugget_from_ingot.json",
            inputs = listOf(item("minecraft:iron_ingot") to 1),
            output = "minecraft:iron_nugget" to 9
        ),
        ResourceSource(
            type = ResourceSource.SourceType.RecipeTypes.SMELTING,
            filename = "iron_nugget_from_smelting.json",
            requiredItems = listOf(ironEquipmentTag to ResourceQuantity.ItemQuantity(1)),
            producedItems = listOf(item("minecraft:iron_nugget") to ResourceQuantity.ItemQuantity(1))
        ),
        blockLoot("iron_ore", "minecraft:raw_iron"),
        // What makes the smelt-equipment route reachable at all, and therefore what makes the
        // expectations below test the scorer rather than the selector's structural rejection.
        recipe(
            "iron_pickaxe.json",
            inputs = listOf(item("minecraft:iron_ingot") to 3, item("minecraft:stick") to 2),
            output = "minecraft:iron_pickaxe" to 1
        )
    )

    // ── unresolved tags ─────────────────────────────────────────────────────

    /**
     * MCO-320: **a route through an unresolved tag must not win by being unresolved.**
     *
     * The scorer returned depth 0 for any tag, so a candidate whose ingredient was an open tag
     * paid no depth penalty and the whole subtree beneath it was invisible. Measured on world 11,
     * `iron_nugget` picked `Smelting <- #smelts_to_iron_nugget` over `Crafting <- iron_ingot` by
     * ten points — and won *because* the sixteen options behind the tag (chainmail boots, iron
     * tools, each itself several ingots) were free. The plan told players to smelt their iron
     * equipment for nuggets.
     *
     * `UnitCostModel` prices a tag as `min over members` — the option the user would actually
     * pick — so the subtree is no longer invisible and this cannot recur by the same mechanism.
     * `ironChain` already models the case: an ingot crafts into nine nuggets, and the tag route
     * smelts one piece of equipment into one nugget.
     *
     * Both halves are asserted, because only the second one localises a regression: the pick, and
     * the reason for it. If the tag ever prices at zero again the second assertion says so
     * directly, rather than leaving someone to infer it from a changed selection.
     */
    @Test
    fun `iron_nugget - an unresolved tag is priced by its members, not free`() {
        val graph = ItemSourceGraphBuilder.buildFromResourceSources(ironChain)
        val model = UnitCostModel(graph)

        val tagCost = model.cost.getValue(ironEquipmentTag.id)
        assertTrue(
            tagCost > 0.0,
            "an open tag must cost what its cheapest member costs, not nothing (was $tagCost)",
        )

        val ranked = model.ranked(item("minecraft:iron_nugget"))
        val fromIngot = ranked.first { it.first.getKey().endsWith("iron_nugget_from_ingot.json") }
        val fromEquipment = ranked.first { it.first.getKey().endsWith("iron_nugget_from_smelting.json") }

        assertTrue(
            fromIngot.second < fromEquipment.second,
            "smelting equipment must lose on cost: ingot=${fromIngot.second} equipment=${fromEquipment.second}",
        )
        assertEquals(
            "minecraft:crafting_shaped:iron_nugget_from_ingot.json",
            plan(ironChain, "minecraft:iron_nugget", amount = 10).sourceKeyOf("minecraft:iron_nugget"),
        )
    }

    // ── planks / sticks ─────────────────────────────────────────────────────

    @Test
    fun `oak_planks - crafting from logs beats breaking placed planks`() {
        val result = plan(plankChain, "minecraft:oak_planks")

        assertEquals("minecraft:crafting_shapeless:oak_planks.json", result.sourceKeyOf("minecraft:oak_planks"))
        assertEquals("minecraft:block:blocks/oak_log.json", result.sourceKeyOf("minecraft:oak_log"))
    }

    /**
     * Was `@Disabled` as a **known mis-rank**: "ENTITY base score (100) outranks the stick recipe
     * (~95) below the recipe threshold, so 'kill witches' is suggested for a handful of sticks",
     * parked pending drop-rate data (MCO-196).
     *
     * It passes now, and not because of drop rates. The scorer compared a mob to a recipe by two
     * base scores four points apart; the cost model compares half a minute per witch against
     * 0.05/4 plus two planks, and the recipe wins by an order of magnitude at every demand. The
     * limitation was the model, not the missing data (MCO-490).
     */
    @Test
    fun `stick - small amount should be crafted from planks, not farmed from witches`() {
        val result = plan(stickChain, "minecraft:stick", amount = 10)

        assertEquals("minecraft:crafting_shaped:stick.json", result.sourceKeyOf("minecraft:stick"))
    }

    @Test
    fun `stick - with drop-rate data, crafting wins even at small demand`() {
        // Witches average well under one stick per kill; with that yield ingested
        // the low-yield penalty makes the recipe win without threshold help.
        val sources = plankChain + listOf(
            recipe(
                "stick.json",
                inputs = listOf(item("minecraft:oak_planks") to 2),
                output = "minecraft:stick" to 4
            ),
            entityLoot("witch", "minecraft:stick", expectedYield = 0.33)
        )

        val result = plan(sources, "minecraft:stick", amount = 10)

        assertEquals("minecraft:crafting_shaped:stick.json", result.sourceKeyOf("minecraft:stick"))
    }

    @Test
    fun `leather - a one-per-kill drop keeps beating the crafting recipe`() {
        val sources = listOf(
            entityLoot("cow", "minecraft:leather", expectedYield = 1.0),
            recipe(
                "leather.json",
                inputs = listOf(item("minecraft:rabbit_hide") to 4),
                output = "minecraft:leather" to 1
            ),
            entityLoot("rabbit", "minecraft:rabbit_hide", expectedYield = 0.5)
        )

        val result = plan(sources, "minecraft:leather")

        assertEquals("minecraft:entity:entities/cow.json", result.sourceKeyOf("minecraft:leather"))
    }

    /**
     * `stick` is the most common intermediate in the game, so where it comes from is worth
     * pinning on its own.
     *
     * This used to assert a **zero-margin tie**: crafting sticks and breaking leaves scored
     * identically, and the planner picked crafting only because `rank()` breaks ties
     * recipe-first. That was a real hazard worth a test — the answer would have flipped on a
     * one-point weight change with nothing else noticing.
     *
     * Under the cost model there is no tie to guard. Four sticks from two planks is cheaper than
     * breaking a leaf block for one, arithmetically and by a margin, so the tie-break is not what
     * decides any more. The expectation is kept and strengthened: crafting must win, and it must
     * win on cost rather than on the order candidates happen to arrive in.
     */
    @Test
    fun `stick - crafting beats breaking leaves on cost, not on the tie-break`() {
        val graph = ItemSourceGraphBuilder.buildFromResourceSources(stickChain)
        val model = UnitCostModel(graph)
        val ranked = model.ranked(item("minecraft:stick"))

        val crafting = ranked.first { it.first.getKey() == "minecraft:crafting_shaped:stick.json" }
        val leaves = ranked.first { it.first.getKey() == "minecraft:block:blocks/oak_leaves.json" }

        assertTrue(
            crafting.second < leaves.second,
            "crafting must win outright, not on a tie-break: craft=${crafting.second} leaves=${leaves.second}",
        )
        assertEquals(
            "minecraft:crafting_shaped:stick.json",
            plan(stickChain, "minecraft:stick").sourceKeyOf("minecraft:stick"),
        )
    }

    /**
     * Renamed 2026-09-03 (MCO-496). This was called *"bulk amount is crafted thanks to the
     * recipe threshold bonus"* and the bonus it named **never fired** in this fixture.
     *
     * `recipeThresholdBonus` withholds itself for an item you could simply mine, and
     * `stickChain` gained `blockLoot("oak_leaves", "minecraft:stick")` on 2026-09-02 — a real
     * `BLOCK` source whose stem is not `stick` and which is not a reversible placed form, so
     * `hasMineableSource("minecraft:stick")` is true and the bonus returns 0. The expectation
     * passed on the recipe-first tie-break at zero margin, which is the exact hazard the test
     * above it documents, in the file `mc-engine/CLAUDE.md` warns about.
     *
     * The fixture is **not** changed to make the old name true: the leaf source is load-bearing
     * for the zero-margin test above, and removing it would hide the production tie again. The
     * bonus is covered instead by the two tests below, which pin both of its branches.
     */
    @Test
    fun `stick - a bulk amount does not change the answer`() {
        val result = plan(stickChain, "minecraft:stick", amount = 256)

        assertEquals("minecraft:crafting_shaped:stick.json", result.sourceKeyOf("minecraft:stick"))
        assertEquals("minecraft:crafting_shapeless:oak_planks.json", result.sourceKeyOf("minecraft:oak_planks"))
        assertEquals("minecraft:block:blocks/oak_log.json", result.sourceKeyOf("minecraft:oak_log"))
        assertTrue(result.complete)
    }

    // ── torch ───────────────────────────────────────────────────────────────

    @Test
    fun `torch - crafting from coal and stick beats own block loot and chest loot`() {
        val sources = stickChain + listOf(
            recipe(
                "torch.json",
                inputs = listOf(item("minecraft:coal") to 1, item("minecraft:stick") to 1),
                output = "minecraft:torch" to 4
            ),
            blockLoot("torch", "minecraft:torch"),
            chestLoot("abandoned_mineshaft", "minecraft:torch"),
            blockLoot("coal_ore", "minecraft:coal")
        )

        val result = plan(sources, "minecraft:torch")

        assertEquals("minecraft:crafting_shaped:torch.json", result.sourceKeyOf("minecraft:torch"))
        assertEquals("minecraft:block:blocks/coal_ore.json", result.sourceKeyOf("minecraft:coal"))
        // Stick resolves to witch loot at this demand (see the disabled stick test);
        // assert it is resolved at all rather than to which source.
        assertNotNull(result.nodes.getValue("minecraft:stick").source)
    }

    // ── tags stay open ──────────────────────────────────────────────────────

    @Test
    fun `chest - crafting wins and the planks tag stays open for the user`() {
        val planksTag = MinecraftTag(
            "minecraft:planks", "Planks",
            listOf(item("minecraft:oak_planks"), item("minecraft:birch_planks"))
        )
        val sources = listOf(
            ResourceSource(
                type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPED,
                filename = "chest.json",
                requiredItems = listOf(planksTag to ResourceQuantity.ItemQuantity(8)),
                producedItems = listOf(item("minecraft:chest") to ResourceQuantity.ItemQuantity(1))
            ),
            blockLoot("chest", "minecraft:chest"),
            chestLoot("shipwreck_supply", "minecraft:chest"),
            recipe(
                "oak_planks.json",
                inputs = listOf(item("minecraft:oak_log") to 1),
                output = "minecraft:oak_planks" to 4,
                type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
            ),
            recipe(
                "birch_planks.json",
                inputs = listOf(item("minecraft:birch_log") to 1),
                output = "minecraft:birch_planks" to 4,
                type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
            ),
            blockLoot("oak_log", "minecraft:oak_log"),
            blockLoot("birch_log", "minecraft:birch_log")
        )

        val result = plan(sources, "minecraft:chest")

        assertEquals("minecraft:crafting_shaped:chest.json", result.sourceKeyOf("minecraft:chest"))
        val tagNode = result.nodes.getValue("minecraft:planks")
        assertEquals(PlanNodeStatus.OPEN_TAG, tagNode.status)
        assertEquals(80, tagNode.quantity)
        assertFalse(result.complete)
        assertEquals(listOf("minecraft:planks"), result.needsAttention.map { it.item.id })
    }

    @Test
    fun `glass - smelting sand beats re-collecting placed glass`() {
        val sandTag = MinecraftTag(
            "minecraft:sand", "Sand",
            listOf(item("minecraft:sand"), item("minecraft:red_sand"))
        )
        val sources = listOf(
            ResourceSource(
                type = ResourceSource.SourceType.RecipeTypes.SMELTING,
                filename = "glass.json",
                requiredItems = listOf(sandTag to ResourceQuantity.ItemQuantity(1)),
                producedItems = listOf(item("minecraft:glass") to ResourceQuantity.ItemQuantity(1))
            ),
            blockLoot("glass", "minecraft:glass"),
            blockLoot("sand", "minecraft:sand"),
            blockLoot("red_sand", "minecraft:red_sand")
        )

        val result = plan(sources, "minecraft:glass")

        assertEquals("minecraft:smelting:glass.json", result.sourceKeyOf("minecraft:glass"))
        assertEquals(PlanNodeStatus.OPEN_TAG, result.nodes.getValue("minecraft:sand").status)
    }

    // ── circular block loot ─────────────────────────────────────────────────

    @Test
    fun `beacon - crafting beats breaking the beacon you placed`() {
        val sources = listOf(
            recipe(
                "beacon.json",
                inputs = listOf(
                    item("minecraft:glass") to 5,
                    item("minecraft:obsidian") to 3,
                    item("minecraft:nether_star") to 1
                ),
                output = "minecraft:beacon" to 1
            ),
            blockLoot("beacon", "minecraft:beacon"),
            blockLoot("glass", "minecraft:glass"),
            blockLoot("obsidian", "minecraft:obsidian"),
            ResourceSource(
                type = ResourceSource.SourceType.LootTypes.BARTER,
                filename = "piglin_bartering.json",
                producedItems = listOf(item("minecraft:obsidian") to ResourceQuantity.ItemQuantity(1))
            ),
            entityLoot("wither", "minecraft:nether_star")
        )

        val result = plan(sources, "minecraft:beacon", amount = 1)

        assertEquals("minecraft:crafting_shaped:beacon.json", result.sourceKeyOf("minecraft:beacon"))
        assertEquals("minecraft:block:blocks/obsidian.json", result.sourceKeyOf("minecraft:obsidian"))
        assertEquals("minecraft:entity:entities/wither.json", result.sourceKeyOf("minecraft:nether_star"))
    }

    @Test
    fun `redstone_lamp - crafting beats breaking the placed lamp`() {
        val sources = listOf(
            recipe(
                "redstone_lamp.json",
                inputs = listOf(item("minecraft:glowstone") to 1, item("minecraft:redstone") to 4),
                output = "minecraft:redstone_lamp" to 1
            ),
            blockLoot("redstone_lamp", "minecraft:redstone_lamp"),
            recipe(
                "glowstone.json",
                inputs = listOf(item("minecraft:glowstone_dust") to 4),
                output = "minecraft:glowstone" to 1
            ),
            blockLoot("glowstone", "minecraft:glowstone_dust", quantity = 3),
            blockLoot("redstone_ore", "minecraft:redstone", quantity = 4)
        )

        val result = plan(sources, "minecraft:redstone_lamp", amount = 4)

        assertEquals("minecraft:crafting_shaped:redstone_lamp.json", result.sourceKeyOf("minecraft:redstone_lamp"))
        assertEquals("minecraft:crafting_shaped:glowstone.json", result.sourceKeyOf("minecraft:glowstone"))
        // "blocks/glowstone.json" produces glowstone_dust, not glowstone — no false circularity.
        assertEquals("minecraft:block:blocks/glowstone.json", result.sourceKeyOf("minecraft:glowstone_dust"))
        assertEquals("minecraft:block:blocks/redstone_ore.json", result.sourceKeyOf("minecraft:redstone"))
    }

    // ── storage blocks ──────────────────────────────────────────────────────

    @Test
    fun `diamond - mining diamond ore beats unpacking a diamond block`() {
        val sources = listOf(
            blockLoot("diamond_ore", "minecraft:diamond"),
            blockLoot("deepslate_diamond_ore", "minecraft:diamond"),
            recipe(
                "diamond_from_diamond_block.json",
                inputs = listOf(item("minecraft:diamond_block") to 1),
                output = "minecraft:diamond" to 9
            ),
            chestLoot("buried_treasure", "minecraft:diamond"),
            recipe(
                "diamond_block.json",
                inputs = listOf(item("minecraft:diamond") to 9),
                output = "minecraft:diamond_block" to 1
            ),
            blockLoot("diamond_block", "minecraft:diamond_block")
        )

        val result = plan(sources, "minecraft:diamond")

        val selected = result.sourceKeyOf("minecraft:diamond")
        assertTrue(
            selected == "minecraft:block:blocks/diamond_ore.json"
                || selected == "minecraft:block:blocks/deepslate_diamond_ore.json",
            "Diamond should be mined from ore, got $selected"
        )
        assertTrue("minecraft:diamond_block" !in result.nodes)
    }

    @Test
    fun `iron_ingot - blasting raw iron beats unpacking blocks, packing nuggets, and chest loot`() {
        // Blasting rather than smelting since MCO-521: a blast furnace does ores and raw metals in
        // half the time (0.08 min against 0.17), which is a fact about the game the scorer had no
        // way to express — it scored both as "a recipe" and the alphabetically earlier file won.
        // The expectation this test is actually named for is unchanged: raw iron beats the block,
        // the nugget and the chest, and neither of the first two enters the plan.
        val result = plan(ironChain, "minecraft:iron_ingot")

        assertEquals("minecraft:blasting:iron_ingot_from_blasting.json", result.sourceKeyOf("minecraft:iron_ingot"))
        assertEquals("minecraft:block:blocks/iron_ore.json", result.sourceKeyOf("minecraft:raw_iron"))
        assertTrue("minecraft:iron_block" !in result.nodes)
        assertTrue("minecraft:iron_nugget" !in result.nodes)
    }

    @Test
    fun `iron_ingot - a bulk amount does not change the answer`() {
        // Was "bulk amount still smelts, with the recipe threshold reinforcing it". The threshold
        // is gone (MCO-522 measured it and it decided nothing worth keeping), so "reinforcing it"
        // no longer names anything. What remains is worth more: the answer must be the *same* at
        // 500 as at the default, because the cost model has one answer at every demand.
        val result = plan(ironChain, "minecraft:iron_ingot", amount = 500)

        assertEquals("minecraft:blasting:iron_ingot_from_blasting.json", result.sourceKeyOf("minecraft:iron_ingot"))
        assertEquals(
            plan(ironChain, "minecraft:iron_ingot").sourceKeyOf("minecraft:iron_ingot"),
            result.sourceKeyOf("minecraft:iron_ingot"),
        )
    }

    /**
     * The reciprocal penalty (MCO-317) demotes "9 nuggets -> 1 ingot" because for iron
     * the nugget side has no real source. Gold is the case where that route is genuinely
     * how players work: a zombified-piglin farm produces nuggets by the thousand, and you
     * craft them up. That farm is expressed as a declared supply, and the supplied bonus
     * (+30) has to outweigh the penalty (-15) or the planner would tell someone with a
     * gold farm to go mining instead.
     */
    private val goldChain = listOf(
        recipe(
            "gold_ingot_from_smelting.json",
            inputs = listOf(item("minecraft:raw_gold") to 1),
            output = "minecraft:gold_ingot" to 1,
            type = ResourceSource.SourceType.RecipeTypes.SMELTING
        ),
        recipe(
            "gold_ingot_from_nuggets.json",
            inputs = listOf(item("minecraft:gold_nugget") to 9),
            output = "minecraft:gold_ingot" to 1,
            type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
        ),
        recipe(
            "gold_nugget_from_ingot.json",
            inputs = listOf(item("minecraft:gold_ingot") to 1),
            output = "minecraft:gold_nugget" to 9
        ),
        blockLoot("gold_ore", "minecraft:raw_gold"),
        blockLoot("nether_gold_ore", "minecraft:gold_nugget", quantity = 4),
        // Zombified piglins drop gold ingots, and leaving them out of this fixture hid what
        // production actually does with them. See the disabled expectation below.
        entityLoot("zombified_piglin", "minecraft:gold_ingot")
    )

    @Test
    fun `gold_ingot - a declared nugget farm beats mining, despite the reciprocal penalty`() {
        val result = plan(
            goldChain,
            "minecraft:gold_ingot",
            amount = 811,
            supplied = mapOf("minecraft:gold_nugget" to SupplySource.Farm("Gold farm"))
        )

        assertEquals(
            "minecraft:crafting_shapeless:gold_ingot_from_nuggets.json",
            result.sourceKeyOf("minecraft:gold_ingot")
        )
        // The farm has to be the reason, not a coincidence: the nuggets must terminate
        // as supplied rather than being gathered on. Without this the assertion above
        // would also hold if the supply were ignored entirely.
        assertEquals(PlanNodeStatus.SUPPLIED, result.nodes.getValue("minecraft:gold_nugget").status)
    }

    /**
     * **KNOWN MIS-RANK — this is what production does, and it is wrong.**
     *
     * Measured against real 1.21.4 data: `gold_ingot` resolves to
     * `entity:entities/zombified_piglin.json` at **100**, beating smelting the ore at 70,
     * because an entity drop scores a flat base and nothing prices how hard the mob is to
     * find. This fixture could not see it until the piglin drop was added, so the expectation
     * below passed for the wrong reason for as long as it has existed.
     *
     * Kept and disabled rather than rewritten to match production: smelting the ore *is* the
     * right answer for a player without a gold farm, so this records intent. It is the same
     * family as `bowl` from turtles and `cake` from a chest — an availability cost the shipped
     * scorer had no way to express, which was one of the arguments for MCO-490.
     *
     * It was `@Disabled` with "KNOWN MIS-RANK: production picks the zombified-piglin drop.
     * MCO-490." That is now fixed and the test is live: pricing a piglin honestly is exactly what
     * the availability multipliers do, so the drop loses to smelting the ore on cost rather than
     * needing a rule.
     */
    @Test
    fun `gold_ingot - without a nugget farm, smelting the ore wins`() {
        val result = plan(goldChain, "minecraft:gold_ingot", amount = 811)

        assertEquals(
            "minecraft:smelting:gold_ingot_from_smelting.json",
            result.sourceKeyOf("minecraft:gold_ingot")
        )
    }

    @Test
    fun `coal - mining coal ore beats unpacking a coal block`() {
        val sources = listOf(
            blockLoot("coal_ore", "minecraft:coal"),
            recipe(
                "coal_from_coal_block.json",
                inputs = listOf(item("minecraft:coal_block") to 1),
                output = "minecraft:coal" to 9
            ),
            recipe(
                "coal_block.json",
                inputs = listOf(item("minecraft:coal") to 9),
                output = "minecraft:coal_block" to 1
            ),
            blockLoot("coal_block", "minecraft:coal_block")
        )

        val result = plan(sources, "minecraft:coal")

        assertEquals("minecraft:block:blocks/coal_ore.json", result.sourceKeyOf("minecraft:coal"))
    }

    @Test
    fun `emerald - mining beats unpacking a chest-looted emerald block`() {
        // The real-graph case the self-block fixtures miss: the storage block is
        // *independently* obtainable (chest loot), so the unpack chain is feasible
        // and not structurally rejected. Mining the ore must still win, and the block
        // must never enter the plan.
        //
        // The rationale used to be the scorer's ("a +160 efficiency bonus would win at 240, except
        // a reciprocal unpack earns no efficiency, so mining at 100 wins"). Under a cost model
        // there is no rule to appeal to — only arithmetic — and the arithmetic exposed that this
        // fixture was lying: `chestLoot(...)` with no yield means **a guaranteed emerald block per
        // temple chest**, i.e. nine emeralds for one chest visit. Against deepslate emerald ore at
        // a ×60 availability factor, unpacking that is genuinely cheaper (1.7 min against 3.0),
        // and the model said so. It was reasoning correctly from a false premise: nothing in
        // vanilla puts an emerald block in a chest, let alone reliably.
        //
        // So the yield is now stated rather than implied. This is the fixture hazard
        // `mc-engine/CLAUDE.md` documents under "a curated expectation is only as good as the
        // source set it models".
        //
        // Note what this test does NOT claim. Mining is not how a player actually gets emeralds —
        // trading is, and then loot. It reads as the answer here only because the fixture holds
        // three sources, and on 1.21.4 (where the real-data check was run) it reads as the answer
        // because **no 1.x version ingests villager trades at all**: 0 trade sources on every
        // version through 1.21.11, against 388 on 26.2.0. So "real data mines emerald" is a fact
        // about missing data, not a vindication of mining.
        //
        // What survives either way is the guard this test is named for: an independently
        // obtainable storage block must not be unpacked to make its own contents. A *cheaper*
        // primary source makes the block lose by more, not less, so the expectation holds on
        // 26.x too — where emerald is a trade. Emerald's own price is MCO-524's problem.
        val sources = listOf(
            blockLoot("emerald_ore", "minecraft:emerald"),
            recipe(
                "emerald_from_emerald_block.json",
                inputs = listOf(item("minecraft:emerald_block") to 1),
                output = "minecraft:emerald" to 9,
                type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
            ),
            recipe(
                "emerald_block.json",
                inputs = listOf(item("minecraft:emerald") to 9),
                output = "minecraft:emerald_block" to 1
            ),
            chestLoot("village_temple", "minecraft:emerald_block", expectedYield = 0.05)
        )

        val result = plan(sources, "minecraft:emerald")

        assertEquals("minecraft:block:blocks/emerald_ore.json", result.sourceKeyOf("minecraft:emerald"))
        assertTrue("minecraft:emerald_block" !in result.nodes, "the storage block must not enter the plan")
    }

    @Test
    fun `iron_nugget - unpacking an ingot still wins when nuggets are otherwise only looted`() {
        // Guards the asymmetry: dropping efficiency on reciprocal unpacks must not
        // over-correct. A nugget has no "mine a nugget" path, so unpacking an ingot
        // (no efficiency, but base crafting) must still beat chest loot — otherwise
        // the plan would tell the player to loot nuggets from chests.
        val sources = listOf(
            recipe(
                "iron_ingot_from_smelting.json",
                inputs = listOf(item("minecraft:raw_iron") to 1),
                output = "minecraft:iron_ingot" to 1,
                type = ResourceSource.SourceType.RecipeTypes.SMELTING
            ),
            blockLoot("iron_ore", "minecraft:raw_iron"),
            recipe(
                "iron_nugget_from_ingot.json",
                inputs = listOf(item("minecraft:iron_ingot") to 1),
                output = "minecraft:iron_nugget" to 9
            ),
            recipe(
                "iron_ingot_from_nuggets.json",
                inputs = listOf(item("minecraft:iron_nugget") to 9),
                output = "minecraft:iron_ingot" to 1
            ),
            chestLoot("bastion_other", "minecraft:iron_nugget")
        )

        val result = plan(sources, "minecraft:iron_nugget")

        assertEquals(
            "minecraft:crafting_shaped:iron_nugget_from_ingot.json",
            result.sourceKeyOf("minecraft:iron_nugget")
        )
    }

    @Test
    fun `copper_ingot - unpacking a layered waxed block is still not efficient`() {
        // The transitive case: copper_ingot can be unpacked from waxed_copper_block,
        // which is not crafted from the ingot directly — it is copper_block + honeycomb,
        // and copper_block is the 9-ingot pack. The reciprocal check must follow that
        // chain, or the waxed unpack keeps its +160 and wins at 240. With containment
        // transitive, the unpack drops to base and the entity drop (100) wins.
        val sources = listOf(
            entityLoot("drowned", "minecraft:copper_ingot"),
            recipe(
                "copper_ingot_from_smelting.json",
                inputs = listOf(item("minecraft:raw_copper") to 1),
                output = "minecraft:copper_ingot" to 1,
                type = ResourceSource.SourceType.RecipeTypes.SMELTING
            ),
            blockLoot("copper_ore", "minecraft:raw_copper"),
            recipe(
                "copper_ingot_from_waxed_copper_block.json",
                inputs = listOf(item("minecraft:waxed_copper_block") to 1),
                output = "minecraft:copper_ingot" to 9,
                type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
            ),
            recipe(
                "waxed_copper_block.json",
                inputs = listOf(item("minecraft:copper_block") to 1, item("minecraft:honeycomb") to 1),
                output = "minecraft:waxed_copper_block" to 1
            ),
            recipe(
                "copper_block.json",
                inputs = listOf(item("minecraft:copper_ingot") to 9),
                output = "minecraft:copper_block" to 1
            ),
            chestLoot("shipwreck_supply", "minecraft:waxed_copper_block"),
            blockLoot("beehive", "minecraft:honeycomb")
        )

        val result = plan(sources, "minecraft:copper_ingot")

        // Smelting rather than the drowned drop since MCO-521 — a furnace and some raw copper is
        // plainly less work than hunting drowned, and pricing it says so (0.17 + raw copper,
        // against half a minute per kill). The claim in this test's name is untouched: whatever
        // wins, it is not unpacking the layered waxed block.
        assertEquals("minecraft:smelting:copper_ingot_from_smelting.json", result.sourceKeyOf("minecraft:copper_ingot"))
        assertTrue("minecraft:waxed_copper_block" !in result.nodes, "the waxed block must not enter the plan")
    }

    @Test
    fun `own-block loot does not ground an unpack chain`() {
        // Without the self-block rule in the acquirability check, the planner
        // would happily plan "unpack iron blocks <- break placed iron blocks".
        val result = plan(ironChain, "minecraft:iron_ingot")

        val ironSources = result.nodes.values.mapNotNull { it.source?.getKey() }
        assertTrue("minecraft:crafting_shaped:iron_ingot_from_iron_block.json" !in ironSources)
        assertTrue("minecraft:block:blocks/iron_block.json" !in ironSources)
    }

    /**
     * MCO-841. A sapling has no recipe, so the self-block-loot gate (which asked only for a
     * recipe or a transform) never closed on it, and once MCO-647 put the leaves at their real
     * one-in-twenty, breaking the sapling you planted won at one swing.
     *
     * The fixture is oak_sapling's real source set on 1.21.11–26.4 bar the wandering trader
     * (which needs an emerald chain to price): the leaves at 0.05, the placed sapling, the potted
     * one, and the two village chests at their real yields.
     */
    @Test
    fun `oak_sapling - breaking leaves beats breaking the sapling you planted`() {
        val sources = listOf(
            blockLoot("oak_leaves", "minecraft:oak_sapling", expectedYield = 0.05),
            blockLoot("oak_sapling", "minecraft:oak_sapling"),
            blockLoot("potted_oak_sapling", "minecraft:oak_sapling"),
            chestLoot("village/village_plains_house", "minecraft:oak_sapling", expectedYield = 0.9593023255813954),
            chestLoot("village/village_weaponsmith", "minecraft:oak_sapling", expectedYield = 1.2850467289719625),
        )

        val result = plan(sources, "minecraft:oak_sapling")
        val price = UnitCostModel(graphOf(sources)).cost.getValue("minecraft:oak_sapling")

        assertEquals("minecraft:block:blocks/oak_leaves.json", result.sourceKeyOf("minecraft:oak_sapling"))
        assertEquals(
            EffortTable.DEFAULT.of(ResourceSource.SourceType.LootTypes.BLOCK) / 0.05,
            price,
            1e-9,
            "twenty leaf blocks a sapling",
        )
    }

    /**
     * MCO-599's first criterion: breaking your own placed block loses to *any* other way to get
     * the item, a chest included. A heavy core has no recipe and no mob, so the gate that asked
     * only for a recipe or a mob drop left "break the heavy core you already have" in at one
     * swing. The fixture is 26.4's real source set.
     */
    @Test
    fun `heavy_core - an ominous vault beats breaking the core you already have`() {
        val sources = listOf(
            blockLoot("heavy_core", "minecraft:heavy_core"),
            chestLoot("trial_chambers/reward_ominous", "minecraft:heavy_core", expectedYield = 0.075),
        )

        val result = plan(sources, "minecraft:heavy_core", amount = 1)

        assertEquals(
            "minecraft:chest:chests/trial_chambers/reward_ominous.json",
            result.sourceKeyOf("minecraft:heavy_core"),
        )
    }

    /**
     * MCO-842. The wither skeleton has dropped its skull at the real 2.5% since MCO-647, and it
     * could not reach the plan: breaking a skull you already placed was priced at one swing,
     * because a mob drop did not count as "another way" to the gate.
     *
     * The fixture is the skull's real source set: the placed block, the mob at 0.025, and the two
     * charged-creeper tables that also hand one out.
     */
    @Test
    fun `wither_skeleton_skull - killing wither skeletons beats breaking the skull you placed`() {
        fun chargedCreeper(stem: String) = ResourceSource(
            type = ResourceSource.SourceType.LootTypes.ENTITY,
            filename = "charged_creeper/$stem.json",
            producedItems = listOf(item("minecraft:wither_skeleton_skull") to ResourceQuantity.ItemQuantity(1))
        )
        val sources = listOf(
            blockLoot("wither_skeleton_skull", "minecraft:wither_skeleton_skull"),
            entityLoot("wither_skeleton", "minecraft:wither_skeleton_skull", expectedYield = 0.025),
            chargedCreeper("root"),
            chargedCreeper("wither_skeleton"),
        )

        val result = plan(sources, "minecraft:wither_skeleton_skull", amount = 3)
        val price = UnitCostModel(graphOf(sources)).cost.getValue("minecraft:wither_skeleton_skull")

        assertEquals(
            "minecraft:entity:entities/wither_skeleton.json",
            result.sourceKeyOf("minecraft:wither_skeleton_skull"),
        )
        assertTrue(price in 90.0..150.0, "a skull is a fortress trip and about forty kills, was $price min")
    }

    /**
     * MCO-842's other half. With the placed head ruled out, a mob head comes from a charged
     * creeper's blast, which was priced as one ordinary kill: `charged_creeper/root.json` at
     * half a minute. The blast needs a thunderstorm, about nine hours of play apart, a lightning
     * rod and a creeper you would rather not stand next to.
     */
    @Test
    fun `zombie_head - a charged creeper costs a thunderstorm, not one kill`() {
        fun chargedCreeper(stem: String) = ResourceSource(
            type = ResourceSource.SourceType.LootTypes.ENTITY,
            filename = "charged_creeper/$stem.json",
            producedItems = listOf(item("minecraft:zombie_head") to ResourceQuantity.ItemQuantity(1))
        )
        val sources = listOf(
            blockLoot("zombie_head", "minecraft:zombie_head"),
            chargedCreeper("root"),
            chargedCreeper("zombie"),
        )

        val result = plan(sources, "minecraft:zombie_head", amount = 1)
        val price = UnitCostModel(graphOf(sources)).cost.getValue("minecraft:zombie_head")

        assertEquals("minecraft:entity:charged_creeper/zombie.json", result.sourceKeyOf("minecraft:zombie_head"))
        assertTrue(price > 540.0, "a head waits for a thunderstorm, was $price min")
    }

    // ── supplied ingredients flip the decision ──────────────────────────────

    private val arrowChain = listOf(
        recipe(
            "arrow.json",
            inputs = listOf(
                item("minecraft:flint") to 1,
                item("minecraft:stick") to 1,
                item("minecraft:feather") to 1
            ),
            output = "minecraft:arrow" to 4
        ),
        entityLoot("skeleton", "minecraft:arrow"),
        blockLoot("gravel", "minecraft:flint"),
        recipe(
            "stick.json",
            inputs = listOf(item("minecraft:oak_planks") to 2),
            output = "minecraft:stick" to 4
        ),
        entityLoot("chicken", "minecraft:feather")
    )

    /**
     * Reviewed 2026-09-02 and left as it is.
     *
     * The cost model prefers crafting here, at 4x cheaper, and for a moment this expectation was
     * changed to match. Even's call on seeing it: **arrows from skeletons is fine.** Arrows are
     * rarely the point of a build, so which of two defensible answers the planner gives is not
     * worth moving, and a player who owns a skeleton farm gets arrows through production data
     * either way.
     *
     * Recorded rather than silently kept, because "the two models disagree here and it does not
     * matter" is a different fact from "the two models agree", and only one of them is true.
     */
    @Test
    fun `arrow - without ingredient farms, a skeleton farm is suggested`() {
        val result = plan(arrowChain, "minecraft:arrow")

        assertEquals("minecraft:entity:entities/skeleton.json", result.sourceKeyOf("minecraft:arrow"))
    }

    @Test
    fun `arrow - with flint, stick and feather farms, crafting is suggested`() {
        val farms = mapOf(
            "minecraft:flint" to SupplySource.Farm("Gravel duper"),
            "minecraft:stick" to SupplySource.Farm("Stick farm"),
            "minecraft:feather" to SupplySource.Farm("Chicken farm")
        )

        val result = plan(arrowChain, "minecraft:arrow", supplied = farms)

        assertEquals("minecraft:crafting_shaped:arrow.json", result.sourceKeyOf("minecraft:arrow"))
        assertEquals(PlanNodeStatus.SUPPLIED, result.nodes.getValue("minecraft:flint").status)
        assertEquals(PlanNodeStatus.SUPPLIED, result.nodes.getValue("minecraft:stick").status)
        assertEquals(PlanNodeStatus.SUPPLIED, result.nodes.getValue("minecraft:feather").status)
    }

    // ── cross-branch truncation is structurally gone ────────────────────────

    @Test
    fun `an ingredient shared between competing recipes is fully resolved in the winning chain`() {
        val sources = listOf(
            // Listed first: would have claimed the shared subtree in a tree model.
            recipe(
                "widget_expensive.json",
                inputs = listOf(item("minecraft:shared") to 1, item("minecraft:junk") to 1),
                output = "minecraft:widget" to 1
            ),
            // Listed second, wins scoring (fewer requirements).
            recipe(
                "widget_cheap.json",
                inputs = listOf(item("minecraft:shared") to 1),
                output = "minecraft:widget" to 1
            ),
            blockLoot("shared_ore", "minecraft:shared"),
            blockLoot("junk", "minecraft:junk")
        )

        val result = plan(sources, "minecraft:widget")

        assertEquals("minecraft:crafting_shaped:widget_cheap.json", result.sourceKeyOf("minecraft:widget"))
        val shared = result.nodes.getValue("minecraft:shared")
        assertEquals(PlanNodeStatus.RAW_GATHER, shared.status)
        assertEquals("minecraft:block:blocks/shared_ore.json", shared.source?.getKey())
        assertTrue(result.complete)
        assertTrue("minecraft:junk" !in result.nodes)
    }

    // ── synthetic sources ───────────────────────────────────────────────────

    @Test
    fun `concrete prefers the powder-and-water mechanic over breaking the placed block`() {
        val sources = listOf(
            blockLoot("white_concrete", "minecraft:white_concrete"),
            recipe(
                "white_concrete.json",
                inputs = listOf(item("minecraft:white_concrete_powder") to 1),
                output = "minecraft:white_concrete" to 1,
                type = ResourceSource.SourceType.MechanicTypes.IN_WORLD_TRANSFORM
            ),
            recipe(
                "white_concrete_powder.json",
                inputs = listOf(
                    item("minecraft:sand") to 4,
                    item("minecraft:gravel") to 4,
                    item("minecraft:white_dye") to 1
                ),
                output = "minecraft:white_concrete_powder" to 8,
                type = ResourceSource.SourceType.RecipeTypes.CRAFTING_SHAPELESS
            ),
            blockLoot("sand", "minecraft:sand"),
            blockLoot("gravel", "minecraft:gravel"),
            blockLoot("dandelion", "minecraft:white_dye")
        )

        val result = plan(sources, "minecraft:white_concrete")

        // The in-world transform counts as a constructive sibling, so breaking the placed
        // concrete is penalised as circular and the transform wins.
        assertEquals("mcorg:in_world_transform:white_concrete.json", result.sourceKeyOf("minecraft:white_concrete"))
        assertEquals(
            ActivityGroup.CRAFT,
            result.activityList.first { it.item.id == "minecraft:white_concrete" }.group
        )
    }

    /**
     * MCO-712. On 26.4-rc-1 brittle ice has exactly one source in the data, its own block loot
     * (Silk Touch, in an Ice Cave). The fixture is that, plus the synthetic transform and the
     * water bucket it spends — the real source set, not a reduced one.
     *
     * What this pins is not a cost comparison: once the transform exists, breaking brittle ice
     * counts as re-collecting a placed block ([isSelfBlockLoot]; brittle ice is not natural
     * terrain), so the ice cave route stops competing. Without the transform that same block
     * loot is the plan, which is the bug.
     */
    @Test
    fun `brittle ice is made by water next to blue ice, not mined out of an ice cave`() {
        val sources = listOf(
            blockLoot("brittle_ice", "minecraft:brittle_ice"),
            recipe(
                "synthetic/brittle_ice.json",
                inputs = listOf(item("minecraft:water_bucket") to 1),
                output = "minecraft:brittle_ice" to 1,
                type = ResourceSource.SourceType.MechanicTypes.IN_WORLD_TRANSFORM
            ),
            ResourceSource(
                type = ResourceSource.SourceType.MechanicTypes.COLLECT,
                filename = "synthetic/water_bucket.json",
                producedItems = listOf(item("minecraft:water_bucket") to ResourceQuantity.ItemQuantity(1))
            )
        )

        val result = plan(sources, "minecraft:brittle_ice", amount = 32)

        assertEquals("mcorg:in_world_transform:synthetic/brittle_ice.json", result.sourceKeyOf("minecraft:brittle_ice"))
        assertTrue(result.complete)
    }

    /**
     * MCO-568. Every competitor here is a real 26.3 source: a water bottle is 1-in-47 per barter
     * and 1-in-100 per cast, a Potion of Healing is 0.4 per abandoned-camp secret chest. Brewing
     * has to beat those on price, not by being the only route in the fixture.
     */
    private val brewingChain = listOf(
        recipe(
            "synthetic/water_bottle.json",
            inputs = listOf(item("minecraft:glass_bottle") to 1),
            output = "minecraft:potion/water" to 1,
            type = ResourceSource.SourceType.MechanicTypes.COLLECT
        ),
        ResourceSource(
            type = ResourceSource.SourceType.LootTypes.BARTER,
            filename = "gameplay/piglin_bartering.json",
            producedItems = listOf(item("minecraft:potion/water") to ResourceQuantity.ExpectedYield(0.0213))
        ),
        ResourceSource(
            type = ResourceSource.SourceType.LootTypes.FISHING,
            filename = "gameplay/fishing.json",
            producedItems = listOf(item("minecraft:potion/water") to ResourceQuantity.ExpectedYield(0.01))
        ),
        chestLoot("abandoned_camp_secret_chest", "minecraft:potion/healing", expectedYield = 0.4),
        recipe("glass_bottle.json", listOf(item("minecraft:glass") to 3), "minecraft:glass_bottle" to 3),
        blockLoot("glass_src", "minecraft:glass"),
        blockLoot("nether_wart", "minecraft:nether_wart", quantity = 3),
        blockLoot("melon_src", "minecraft:glistering_melon_slice"),
        entityLoot("creeper", "minecraft:gunpowder", expectedYield = 1.5),
        recipe(
            "brewing/potion_water_nether_wart.json",
            inputs = listOf(item("minecraft:potion/water") to 3, item("minecraft:nether_wart") to 1),
            output = "minecraft:potion/awkward" to 3,
            type = ResourceSource.SourceType.RecipeTypes.BREWING
        ),
        recipe(
            "brewing/potion_awkward_glistering_melon_slice.json",
            inputs = listOf(item("minecraft:potion/awkward") to 3, item("minecraft:glistering_melon_slice") to 1),
            output = "minecraft:potion/healing" to 3,
            type = ResourceSource.SourceType.RecipeTypes.BREWING
        ),
        recipe(
            "brewing/potion_healing_gunpowder.json",
            inputs = listOf(item("minecraft:potion/healing") to 3, item("minecraft:gunpowder") to 1),
            output = "minecraft:splash_potion/healing" to 3,
            type = ResourceSource.SourceType.RecipeTypes.BREWING
        ),
    )

    @Test
    fun `potion of healing is brewed from a filled water bottle, not looted from a camp`() {
        val result = plan(brewingChain, "minecraft:potion/healing", amount = 11)

        assertEquals(
            "minecraft:brewing:brewing/potion_awkward_glistering_melon_slice.json",
            result.sourceKeyOf("minecraft:potion/healing")
        )
        assertEquals("minecraft:brewing:brewing/potion_water_nether_wart.json", result.sourceKeyOf("minecraft:potion/awkward"))
        assertEquals("mcorg:collect:synthetic/water_bottle.json", result.sourceKeyOf("minecraft:potion/water"))
        assertTrue(result.complete)
    }

    @Test
    fun `a splash potion is brewed with gunpowder, in whole brews of three`() {
        val result = plan(brewingChain, "minecraft:splash_potion/healing", amount = 11)

        assertEquals("minecraft:brewing:brewing/potion_healing_gunpowder.json", result.sourceKeyOf("minecraft:splash_potion/healing"))
        val activities = result.activityList.associateBy { it.item.id }
        val splash = activities.getValue("minecraft:splash_potion/healing")
        assertEquals(4, splash.crafts, "11 bottles is four brews of three")
        assertEquals(1, splash.leftover)
        assertEquals(4, activities.getValue("minecraft:gunpowder").quantity, "one gunpowder per brew, not per bottle")
        assertEquals(12, activities.getValue("minecraft:potion/healing").quantity)
    }

    /**
     * MCO-853. Every competitor is the real 26.4 source: three emeralds to a level-1 fisherman for
     * a cod bucket, three to the wandering trader for a pufferfish one, and the emeralds sold for
     * clay to a level-1 mason, which is what an emerald costs on 26.4. The catch has to beat the
     * trades on price — warm ocean trip and all — not by being the only route in the fixture.
     */
    private val fishBucketChain = listOf(
        recipe(
            "fisherman/1/emerald_cod_bucket.json",
            inputs = listOf(item("minecraft:emerald") to 3),
            output = "minecraft:cod_bucket" to 1,
            type = ResourceSource.SourceType.TradeTypes.FISHERMAN
        ),
        recipe(
            "wandering_trader/emerald_pufferfish_bucket.json",
            inputs = listOf(item("minecraft:emerald") to 3),
            output = "minecraft:pufferfish_bucket" to 1,
            type = ResourceSource.SourceType.TradeTypes.WANDERING_TRADER
        ),
        recipe(
            "mason/1/clay_ball_emerald.json",
            inputs = listOf(item("minecraft:clay_ball") to 10),
            output = "minecraft:emerald" to 1,
            type = ResourceSource.SourceType.TradeTypes.MASON
        ),
        blockLoot("clay", "minecraft:clay_ball", quantity = 4),
        ResourceSource(
            type = ResourceSource.SourceType.MechanicTypes.COLLECT,
            filename = "synthetic/water_bucket.json",
            producedItems = listOf(item("minecraft:water_bucket") to ResourceQuantity.ItemQuantity(1))
        ),
        recipe(
            "synthetic/bucket_cod.json",
            inputs = listOf(item("minecraft:water_bucket") to 1),
            output = "minecraft:cod_bucket" to 1,
            type = ResourceSource.SourceType.LootTypes.ENTITY_INTERACT
        ),
        recipe(
            "synthetic/bucket_pufferfish.json",
            inputs = listOf(item("minecraft:water_bucket") to 1),
            output = "minecraft:pufferfish_bucket" to 1,
            type = ResourceSource.SourceType.LootTypes.ENTITY_INTERACT
        ),
    )

    @Test
    fun `a fish bucket is caught with a water bucket, not bought from a trader`() {
        listOf("cod", "pufferfish").forEach { fish ->
            val result = plan(fishBucketChain, "minecraft:${fish}_bucket", amount = 4)

            assertEquals(
                "minecraft:entity_interact:synthetic/bucket_$fish.json",
                result.sourceKeyOf("minecraft:${fish}_bucket"),
                fish
            )
            assertEquals("mcorg:collect:synthetic/water_bucket.json", result.sourceKeyOf("minecraft:water_bucket"))
            assertTrue(result.complete, fish)
        }
    }

    @Test
    fun `honey bottle prefers bottling a beehive over chest loot`() {
        val sources = listOf(
            chestLoot("village_temple", "minecraft:honey_bottle"),
            recipe(
                "beehive_bottle.json",
                inputs = listOf(item("minecraft:glass_bottle") to 1),
                output = "minecraft:honey_bottle" to 1,
                type = ResourceSource.SourceType.LootTypes.BLOCK_INTERACT
            ),
            blockLoot("glass_bottle_src", "minecraft:glass_bottle")
        )

        val result = plan(sources, "minecraft:honey_bottle")

        assertEquals("minecraft:block_interact:beehive_bottle.json", result.sourceKeyOf("minecraft:honey_bottle"))
    }

    @Test
    fun `water is obtainable by collecting or breaking ice and groups under gather`() {
        val sources = listOf(
            recipe(
                "water.json",
                inputs = emptyList(),
                output = "minecraft:water" to 1,
                type = ResourceSource.SourceType.MechanicTypes.COLLECT
            ),
            blockLoot("ice", "minecraft:water")
        )

        val result = plan(sources, "minecraft:water")

        assertTrue(result.nodes.getValue("minecraft:water").status != PlanNodeStatus.BLOCKED, "water must be obtainable")
        assertEquals(
            ActivityGroup.GATHER,
            result.activityList.first { it.item.id == "minecraft:water" }.group
        )
    }

    /**
     * MCO-490. A rare drop is rare *by how much*, and the planner has to keep that.
     *
     * `LOW_YIELD_PENALTY_CAP = 60` used to clamp the sub-one-yield penalty at exactly the loot
     * base score, so every candidate below a 0.25 yield landed on a score of 0 — not expensive,
     * indistinguishable. On real 1.21.4 data three items had *every* candidate flattened that
     * way (`base 60  lowYield -60`), and the pick then fell through to the alphabetical
     * source-key tie-break. That is how `music_disc_13` came to be sourced from
     * `chests/ancient_city.json` ahead of `simple_dungeon` and `woodland_mansion`: "a" sorts
     * first, and the ancient city is the most expensive chest in the game to reach.
     *
     * The fixture is that shape reduced: two chests, one 25x rarer, alphabetically ordered so
     * the rare one wins any tie. Nothing in the suite reached the clamp before this — the only
     * expected yields anywhere were 0.33, 0.5 and 1.0, none of which bind it.
     */
    @Test
    fun `a much rarer chest loses to a common one, rather than tying at the cap`() {
        val sources = listOf(
            chestLoot("ancient_city", "minecraft:music_disc_13", expectedYield = 0.008),
            chestLoot("simple_dungeon", "minecraft:music_disc_13", expectedYield = 0.2),
        )

        val result = plan(sources, "minecraft:music_disc_13")

        assertEquals(
            "minecraft:chest:chests/simple_dungeon.json",
            result.sourceKeyOf("minecraft:music_disc_13"),
            "the 1-in-5 chest must beat the 1-in-125 one; tying them hands the pick to the id sort"
        )
    }

    // ── the wandering trader (MCO-850) ──────────────────────────────────────

    /**
     * A wandering trader's trade. [filename] is the stem of the real trade file, which is what
     * [WanderingTraderTrades] looks the trade's chance up by.
     */
    private fun traderTrade(filename: String, emeralds: Int, produces: String) = ResourceSource(
        type = ResourceSource.SourceType.TradeTypes.WANDERING_TRADER,
        filename = "wandering_trader/$filename.json",
        requiredItems = listOf(item("minecraft:emerald") to ResourceQuantity.ItemQuantity(emeralds)),
        producedItems = listOf(item(produces) to ResourceQuantity.ItemQuantity(1)),
    )

    @Test
    fun `pufferfish_bucket - a trader-only item costs the traders it takes to find the trade`() {
        // The real data has no other route: bucketing a pufferfish is not a source in the graph,
        // so the trader is the answer whatever it costs, and what is being pinned is the price.
        // A pufferfish bucket is one of 80 common trades and a trader offers 5 of them, so it
        // takes 16 traders on average, each about 4.7 hours of play apart, and the one that has
        // it sells 4. Four traders per bucket, about 19 hours. At the flat eight minutes this
        // replaced it cost 11.4 minutes on 26.4.
        val sources = listOf(
            blockLoot("emerald_ore", "minecraft:emerald"),
            traderTrade("emerald_pufferfish_bucket", emeralds = 3, produces = "minecraft:pufferfish_bucket"),
        )

        val result = plan(sources, "minecraft:pufferfish_bucket", amount = 1)
        val model = UnitCostModel(graphOf(sources))
        val emerald = model.cost.getValue("minecraft:emerald")
        val bucket = model.cost.getValue("minecraft:pufferfish_bucket")

        assertEquals(
            "minecraft:trade/wandering_trader:wandering_trader/emerald_pufferfish_bucket.json",
            result.sourceKeyOf("minecraft:pufferfish_bucket"),
        )
        assertEquals(EffortTable.TRADER_WAIT * 80 / 5 / 4 + 3 * emerald, bucket, 1e-6)
        assertTrue(bucket > 10 * 60, "four traders is most of a day of play, not minutes: $bucket min")
    }

    @Test
    fun `nautilus_shell - with emeralds farmed, a nautilus still beats waiting for a trader`() {
        // The real 26.4 sources: a nautilus drops a shell one kill in twenty (10 min), and a
        // wandering trader sells one for 5 emeralds. With emeralds priced, the old flat eight
        // minutes already lost (8 + 5 emeralds = 13.6). In a world that farms emeralds they
        // cost nothing, and the trader won at 8 — a trade a player meets once in 16 traders,
        // which then sells 5: about 3.2 traders, some 15 hours, per shell.
        // That is the case where a stored plan changes: with nothing supplied, no item on
        // master switches source.
        val sources = listOf(
            blockLoot("emerald_ore", "minecraft:emerald"),
            traderTrade("emerald_nautilus_shell", emeralds = 5, produces = "minecraft:nautilus_shell"),
            entityLoot("nautilus", "minecraft:nautilus_shell", expectedYield = 0.05),
        )

        val result = plan(
            sources,
            "minecraft:nautilus_shell",
            amount = 1,
            supplied = mapOf("minecraft:emerald" to SupplySource.Farm("Emerald farm")),
        )

        assertEquals(
            "minecraft:entity:entities/nautilus.json",
            result.sourceKeyOf("minecraft:nautilus_shell"),
        )
    }
}
