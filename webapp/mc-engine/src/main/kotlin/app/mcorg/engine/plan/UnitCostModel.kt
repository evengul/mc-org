package app.mcorg.engine.plan

import app.mcorg.domain.model.minecraft.MinecraftId
import app.mcorg.domain.model.minecraft.MinecraftTag
import app.mcorg.domain.model.minecraft.PlacedForm
import app.mcorg.domain.model.minecraft.PlacedForms
import app.mcorg.domain.model.resources.ResourceSource.SourceType
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.model.SourceNode

/**
 * **How the planner decides where everything comes from.** [PlanSelector] ranks candidate
 * sources by this, and so does the drill's source picker through [SourceRanking] — one model,
 * one ordering, so the plan and the picker cannot disagree about what "best" means.
 *
 * It was a read-only sketch until MCO-521, proposed as a replacement for the additive
 * `SelectionScorer` and run beside it so the disagreements could be read before anything was
 * ripped out. That comparison is over: the scorer is deleted (MCO-490 step 4), so the passages
 * below that argue *against* it are the record of why this shape was chosen, not a live
 * comparison you can re-run.
 *
 * ## What it is
 *
 * One number per item: **how long a unit of it takes to acquire**, in minutes, following the
 * cheapest chain. Not a score — a cost, in a unit you can argue about.
 *
 * ```
 * c(item)     = min over its sources s of cost(s, item)
 * cost(s, i)  = effort(s.type) / yield(s, i)  +  Σ_req (qty_req / qty_out(s, i)) · c(req)
 * c(tag)      = min over members
 * c(supplied) = 0
 * ```
 *
 * Computed by the same relaxation the depth walk should have used: every cost starts at
 * infinity and only ever decreases, so cycles never improve anything and need no
 * visiting-set guard, and the answer does not depend on who asked.
 *
 * ## Why this shape
 *
 * The retired `SelectionScorer` added eight constants in incommensurable units — a base score in points,
 * a count of ingredients, a hop count, a yield ratio, a demand step. None of them is weighted
 * by **quantity**, which is what acquisition cost actually turns on: one ingot makes nine
 * nuggets, and three ingots plus two sticks make one pickaxe. That is why each fix has had to
 * be fitted into the window left by the previous one, and why the windows keep narrowing.
 *
 * Here the factors are commensurable by construction, so several existing penalties stop
 * being rules and start being consequences:
 *
 * - **Pack/unpack cycles.** An ingot from a block costs `effort/9 + (1/9)·c(block)`, and the
 *   block costs `effort + 9·c(ingot)` — so the route is always dearer than the ingot itself
 *   and can never win. `RECIPROCAL_PENALTY` (and its hand-swept [11,15] window) is not needed.
 * - **Breaking what you placed.** [selfCost] makes a self-block-loot source cost the item plus
 *   the effort of breaking it, which is strictly worse than any other route to the item.
 *   `SELF_BLOCK_LOOT_PENALTY = 200` is not needed.
 * - **Low-yield drops.** Dividing by expected yield *is* the penalty: 0.33 sticks per witch
 *   kill costs three kills. `LOW_YIELD_PENALTY_WEIGHT` is not needed — and it turned out to be
 *   unpinned by any test, so nothing records what it was meant to do. Its ceiling is already
 *   gone: it saturated three items' candidates to a dead tie and the pick fell through to the
 *   alphabetical source key, which is how a music disc came to be sourced from an ancient city.
 * - **Depth and ingredient count.** Both are crude proxies for the summed cost of the chain,
 *   which this sums directly. Neither is needed, which matters because depth was measured to
 *   be a flat `d1` on 96 of 98 real candidates — a constant wearing a metric's clothes.
 *
 * ## One answer at every demand, and that is decided rather than defaulted
 *
 * This model has no demand term, where the retired scorer had one: a recipe-threshold bonus
 * that fired at a hard-coded demand of 100. Swapping models therefore drops demand-sensitivity
 * entirely, so MCO-522 measured what that costs before it could happen by nobody noticing.
 *
 * On 1.21.4 / world 3, 28 of 996 items change their committed source with demand. Priced against
 * the end each one drops — not against the cheaper end, which scores a matched end against itself
 * — **25 are a strict improvement, 3 are ties, and none is a loss.** The threshold was never
 * modelling size: on 19 items it swung between two answers that a third source beats outright
 * (wool is sheared rather than killed or crafted; iron, gold and copper are blasted), on 7 it
 * corrected a bad small-demand default this model reaches at every size, and on `leather` it
 * introduced an error — crafting from four rabbit hides at 0.5 hide per kill is 4.05 min against
 * 0.50 min for a cow.
 *
 * Re-run on 26.2.0, which matters because **no 1.x version ingests villager trades at all** (0
 * trade sources through 1.21.11, against 388 on 26.2.0) — so 1.21.4 could not see the one source
 * type shaped like a big setup amortised over many units, which is the case for a demand term at
 * its strongest. There, **0 of 1127 items move with demand**. The case is weaker on that version,
 * not stronger.
 *
 * So the `effort = setup/demand + per_unit` alternative from MCO-490 is **not** taken: it would
 * double every entry in [EffortTable] into two hand-set numbers to buy behaviour that measures as
 * worthless. A fixed cost that genuinely does not divide per item — one trip to the mine buying
 * cobblestone, coal and iron at once — is real, but it belongs to the assembled plan rather than
 * to unit cost, which is MCO-493's conclusion and `PlanQuantifier`'s job. Re-run
 * `cost-diagnostics demands=10,100,1000` before reopening this; the reason the question needed
 * asking twice is that the first measurement went stale behind MCO-497/498/501.
 *
 * ## What it does not decide
 *
 * Effort per source type is the one felt input left, and it stays felt — Mojang's data has
 * quantities and drop rates but no notion of how long anything takes a player. The gain is
 * that there is **one** table of interpretable numbers to argue about, in minutes, rather
 * than eight interacting constants in points; and that it can be swept against
 * `CuratedSelectionTest` as a calibration set rather than tuned until the suite goes green.
 *
 * ## What the calibration sweep found (1.21.4, world 3, 992 multi-source items)
 *
 * Every entry in [EffortTable.DEFAULT] was swept across its plausible range with
 * `cost-diagnostics sweep`. Three results are about the *model*, not its constants, and are
 * worth more than the table:
 *
 * - **Most of the table decides nothing.** Nine of the twenty-one entries — smithing,
 *   campfire, block-interact, in-world transform, entity-interact, archaeology, equipment, and
 *   both trade rows — move not one selection anywhere in their range. They are not calibrated
 *   numbers; they are placeholders, and should be read as such. *(The trade rows are no longer
 *   among them, and never were: they read inert because this sweep is 1.21.4, which ingests no
 *   trades at all. Swept on 26.2.0 they move 27 selections at the bottom of the range and 2 at
 *   the top — MCO-524. A row reading "inert" is a claim about the version, not the constant.)*
 * - **Effort per source *type* is the wrong grain for the cases that matter.** One number
 *   covers all 995 block sources, so mining an emerald costs what mining dirt costs. *(That
 *   particular case is fixed — emerald ore carries a x60 availability factor — which is why
 *   trades no longer need a brake to stop the planner buying everything: 11 of 1127 items are
 *   won by a trade at an honest transaction price, and what holds the line is a correctly
 *   priced emerald.)* `GIFT` lumps
 *   a chicken laying an egg in with winning a raid. Trade level (`cleric/5/...`) is in the
 *   source filename and would separate a novice trade from a master one. The next real gain
 *   in this model is per-source effort, not a better per-type number.
 * - **Two things it prices are artefacts of the ingested data, and no constant fixes them.**
 *   The fishing loot sub-tables (`gameplay/fishing/treasure.json`, `junk.json`) are ingested
 *   as standalone sources alongside their parent, so a name tag reads as 1-in-6 per cast
 *   rather than 1-in-6 of a 5% roll; and nothing in the graph *grows a crop*, so wheat's only
 *   priced route is a village chest, at any chest value.
 *
 * ## Structure loot is priced by the structure (MCO-501)
 *
 * The sweep's second finding above — that per-*type* effort is the wrong grain — had a sharper
 * consequence than mispriced ore. A block-loot source that happens to be a **crafted** block
 * cost one bare block-break, and its ingredients cost nothing, because a loot source consumes
 * nothing. So the cheapest way to obtain obsidian was to break an ender chest (0.01 min, eight
 * obsidian a swing) — the 8.2-minute item you need eight obsidian to build. `charcoal` from a
 * campfire and `soul_soil` from a soul campfire were the same shape.
 *
 * The fix is not a rule against the route. It is that the route was **free**:
 *
 * - [StructureDensity] derives, from the server jar, how rare each structure is and which
 *   blocks its templates place. An ender chest is `end_cities` only, one per 400 chunks.
 * - [EffortTable.STRUCTURE_ACCESS] adds the half the jar does not have — what it costs to
 *   *reach* a dimension — as five curated numbers rather than one per structure.
 * - Where no structure places the block at all, [manufacturedBlockCost] charges what building
 *   it cost, because building it is then the only way to have one.
 *
 * Two things this deliberately does not do, both measured rather than assumed:
 *
 * - **It does not price a block merely because a structure contains one.** Villages are built
 *   out of cobblestone, sand, dirt and oak logs. Gating on those moved cobblestone 0.05 -> 0.43
 *   min and rerouted dirt through mycelium, so the factor applies only to blocks that can be
 *   *made* — where finding one is an alternative to making it.
 * - **It says nothing about how many you need.** A structure's blocks are not consumed by
 *   finding it, so `BLOCKS_PER_VISIT` is a flat eight. One lectern for a trading hall, fifteen
 *   bookshelves for an enchanting setup and five hundred for a library are three different
 *   answers and this model gives one. Deriving the count per template is the follow-up.
 */
class UnitCostModel(
    private val graph: ItemSourceGraph,
    private val supplied: Set<String> = emptySet(),
    private val effort: EffortTable = EffortTable.DEFAULT,
    /**
     * Relaxation passes. Convergence needs one pass per link in the longest chain that is
     * still improving; 64 is far above anything real (the deepest measured chain is 3) and
     * the loop exits early the moment a pass changes nothing.
     */
    private val maxPasses: Int = 64,
    /**
     * Diagnostics only: fixes the order [relax] sweeps items in. Null uses the graph's own
     * order, which is what production would do. Supplying a permutation is how the audit
     * checks whether any answer depends on that order.
     */
    private val itemOrder: List<app.mcorg.engine.model.ItemNode>? = null,
) {

    /**
     * The caller's table, bound to the blocks *this graph* says can be made.
     *
     * The structure half of [EffortTable.findFactor] needs a fact the table cannot hold —
     * whether a block has a recipe — so it is supplied here, once, from the graph. Every
     * price and every diagnostic reads this rather than the constructor argument, so the
     * "how hard this one is to reach" line a caller prints cannot drift from the number
     * that actually produced the cost.
     */
    private val boundEffort: EffortTable by lazy { effort.withCraftableBlocks(craftableBlocks()) }

    /** Diagnostics: the table this model was built with, so a caller can vary its grain. */
    val effortTable: EffortTable get() = boundEffort

    /**
     * Blocks the graph knows a deliberate way to make, restricted to those a structure
     * template actually places — the only ones [EffortTable] asks about, and small enough
     * (a few dozen on 1.21.4) that the restriction keeps the set honest rather than a
     * second copy of the item registry.
     *
     * Two exclusions, and they are the same argument twice. A structure containing a block is
     * only evidence about its cost when the structure is *how you get it*:
     *
     * - [isPlanted] — you plant a crop, and a village farm happening to contain wheat has
     *   nothing to do with what wheat costs you.
     * - [NaturalBlocks.isNatural] — you mine terrain, and a desert village happening to be built
     *   out of terracotta has nothing to do with what terracotta costs you. A badlands is made
     *   of it (MCO-527).
     *
     * Without the second, terracotta was charged 5.9x a plain block for a structure trip it does
     * not need — the same category error [isPlanted] was added to fix, arriving through terrain
     * instead of through crops.
     *
     * What it costs to reach a *biome* is a real question and is not this one. It is per-world
     * rather than per-version, so nothing here can answer it; MCO-525 is where it lives. Until
     * then natural terrain is priced as terrain, which understates a badlands and overstates
     * nothing.
     */
    private fun craftableBlocks(): Set<String> =
        graph.getAllItems()
            .map { it.itemId }
            .filterTo(HashSet()) { id ->
                StructureDensity.setsContaining(id).isNotEmpty() &&
                    isBuiltOnly(id) &&
                    !isPlanted(id) &&
                    !NaturalBlocks.isNatural(id)
            }

    /**
     * Does the graph's own curated table say this block is *planted*?
     *
     * A crop defeats the craftable gate on a technicality: `wheat` is placed by village farm
     * templates and it does have a recipe (nine of it unpacks from a hay block), so it looked
     * like a craftable structure block and was priced at a village trip — 0.625 min against the
     * 0.05 of swinging at your own field. Which is the cobblestone error again, arriving by a
     * different door.
     *
     * [PlacedForm.Relation.GROWS] is the fact that settles it, and it is already written down:
     * you plant these, and a village happening to contain some has nothing to do with what one
     * costs you. Note this asks about the *block*, keyed by the same id — the structure snapshot
     * and this table both speak block ids.
     */
    private fun isPlanted(blockId: String): Boolean =
        PlacedForms.relationOf(blockId, blockId) == PlacedForm.Relation.GROWS

    /** Minutes per unit for every item and tag in the graph. [UNREACHABLE] where nothing produces it. */
    val cost: Map<String, Double> by lazy { relax() }

    private var passes: Int = -1
    private var settled: Boolean = false

    /**
     * Diagnostics: how many sweeps [relax] needed. Equal to [maxPasses] means it never settled.
     *
     * Reading this realises [cost] first. Without that the flag answers for a relaxation that has
     * not happened — a caller who asks before touching any cost is told `-1` and `false`, which
     * reads as "did not converge" rather than "did not run". That is exactly how it was misread
     * the first time.
     */
    val passesUsed: Int get() { cost; return passes }

    /** Diagnostics: true when a sweep changed nothing, i.e. the answer is a real fixpoint. */
    val converged: Boolean get() { cost; return settled }

    /**
     * The cheapest source for [item], or null when nothing produces it at a finite cost.
     *
     * **Equal costs are broken the way [PlanSelector] breaks them** — recipe first, then by
     * source key — rather than by whichever source the graph's iteration order happened to
     * hand over first. This is not a preference smuggled in as a tie-break: when two routes
     * cost the same the model has, by construction, no opinion, and an arbitrary answer there
     * is noise that reads as disagreement. Measured on 1.21.4 it is a third of the gap — 53 of
     * the 158 disagreements with the shipped scorer were exact-cost ties, most of them
     * `chiseled_*` blocks where crafting from two slabs and cutting one brick are the same
     * stone and the same click.
     */
    fun best(item: MinecraftId): SourceNode? = tiedBest(item).firstOrNull()

    /**
     * Every source that could actually ground a chain for [item], with its cost, cheapest first —
     * leaving out a source of unknown yield that a known one outranks ([preferredSources]), since
     * "the alternative would cost nothing" is not a number that source can honestly give.
     *
     * Diagnostics only, and read-only. [best] answers "what should I do"; this answers "what
     * would the alternatives have cost", which is the question behind any rule that trades
     * minutes for something else — MCO-493's dominance rule needs exactly this to be given a
     * number instead of a guess.
     */
    fun rankedFeasible(item: MinecraftId): List<Pair<SourceNode, Double>> {
        val preferred = chosenSources(item)
        return ranked(item).filter { it.second < UNREACHABLE && it.first in preferred }
    }

    /**
     * **Every** source for [item], cheapest first, with what each one costs.
     *
     * The difference from [rankedFeasible] is the whole reason this exists: a source that cannot
     * be priced is kept, at [UNREACHABLE], and therefore sorts last. Two callers need that and
     * neither can use a filtered list.
     *
     * - [PlanSelector] ranks all candidates and walks them in two passes, falling back to one
     *   whose chain merely does not cycle when nothing is completable. Handing it a filtered list
     *   would turn "no good option" into "no option", which is a `BLOCKED` root instead of a plan
     *   that shows where it broke.
     * - The drill's source picker **must still offer what it cannot price** — the user is allowed
     *   to pin something the model has no number for, and an option that silently vanishes from a
     *   picker is worse than one listed last.
     *
     * This is also the single definition of "the order" for the whole product (MCO-521). The
     * picker, the tag-member ranking and the planner all read it, so they cannot drift into
     * disagreeing about what "best" means — which they would the moment two of them sorted
     * separately. Ties break the way [tiedBest] documents: recipe first, then source key.
     */
    fun ranked(item: MinecraftId): List<Pair<SourceNode, Double>> {
        val feasible = feasibleSources(item)
        val preferred = chosenSources(item)
        return graph.getSourcesForItem(item)
            .map { source -> source to if (source in feasible) costOf(source, item) else UNREACHABLE }
            .sortedWith(
                // A source of unknown yield that a known one outranks ([preferredSources]) keeps its
                // own price — the picker shows a real number for the husk — but sorts after every
                // known source the planner can use, and before anything with no price at all.
                compareBy<Pair<SourceNode, Double>> {
                    when {
                        it.second >= UNREACHABLE -> 2
                        it.first in preferred -> 0
                        else -> 1
                    }
                }
                    .thenBy { it.second }
                    .thenByDescending { it.first.sourceType.isRecipe() }
                    .thenBy { it.first.getKey() }
            )
    }

    /**
     * Every source that ties for cheapest, in the order [best] would take them.
     *
     * A list of one is the ordinary case: the model has an opinion and this is it. A longer
     * list is the model saying it has **no** opinion — the routes cost the same, and the order
     * is the declared tie-break rather than a judgement. That distinction is invisible through
     * [best] alone, which is why measuring how much of the plan rests on a tie needs this.
     *
     * Read-only, and it changes no ranking: [best] is defined as this list's head.
     */
    fun tiedBest(item: MinecraftId): List<SourceNode> {
        val candidates = chosenSources(item)
            .map { it to costOf(it, item) }
            .filter { it.second < UNREACHABLE }
        val cheapest = candidates.minOfOrNull { it.second } ?: return emptyList()
        return candidates
            .filter { it.second <= cheapest + TIE_EPSILON * kotlin.math.max(1.0, cheapest) }
            .map { it.first }
            .sortedWith(
                compareByDescending<SourceNode> { it.sourceType.isRecipe() }
                    .thenBy { it.getKey() }
            )
    }

    /**
     * The sources for [item] that could actually ground a chain — the structural half of the
     * decision, taken before any arithmetic.
     *
     * ## Why a cost model still needs this
     *
     * The model's own documentation used to claim that relaxing from +∞ meant "cycles never
     * improve anything and need no visiting-set guard". That is true only when a source
     * consumes at least as many of the item as it produces. It does not hold for a recipe with
     * **loop gain below 1**, and Minecraft ships nineteen of them: an armour-trim duplication
     * recipe takes one template and gives two, so
     *
     * ```
     * c = (small ingredient cost) + c/2   ->   c = 2 * (small ingredient cost)
     * ```
     *
     * converges perfectly well, to a number that beat the only real source (an ancient-city
     * chest) by a factor of 2700. The model was recommending "to obtain an ancient-city trim
     * template, take an ancient-city trim template and seven diamonds". Relaxation converges on
     * such a cycle; it does not reject it, because a fixpoint is a fixpoint whether or not it
     * describes anything a player can do.
     *
     * That is why this is a guard and not a penalty. No arithmetic makes a self-referential
     * derivation *expensive enough* — it has to be unavailable. [PlanSelector.feasible] and
     * [PlanSelector.acquirable] already ask this question for the shipped planner; this asks the
     * same one, so the two models agree on what is possible and disagree only about what is
     * cheap.
     *
     * ## The two conditions
     *
     * 1. **A source requiring the item it produces is rejected outright.** This is the
     *    duplication case, and it also removes the slow geometric series that made the
     *    relaxation need 67 passes when it was budgeted 64 and silently did not converge.
     * 2. **A requirement that cannot be obtained while avoiding the item is rejected.** Reaching
     *    the item somewhere below is not disqualifying on its own — `iron_nugget` from an ingot
     *    is legitimate even though `iron_ingot` also has a nine-nugget recipe, because the ingot
     *    has another route (smelting raw iron). The question is existential over chains, not
     *    universal: is there *some* way to get this ingredient that does not come back here.
     *
     * Computed once per item and cached: it is a property of the graph, not of the costs, so it
     * cannot change as the relaxation settles.
     */
    private fun feasibleSources(item: MinecraftId): Set<SourceNode> =
        feasibilityMemo.getOrPut(item.id) {
            graph.getSourcesForItem(item).filterTo(LinkedHashSet()) { source ->
                val requirements = graph.getRequiredItems(source)
                requirements.none { it.itemId == item.id } &&
                    requirements.all { acquirableAvoiding(it.item, item.id, HashMap()) }
            }
        }

    private val feasibilityMemo = HashMap<String, Set<SourceNode>>()

    /**
     * The [feasibleSources] the planner may actually choose between: all of them, unless some
     * have a known yield and some do not, in which case only the known ones (MCO-651).
     *
     * A source of unknown yield is a drop Mojang's data gives no rate for, because it needs a
     * circumstance — a husk riding a camel husk drops rabbit feet, a creeper killed by a skeleton
     * drops a disc. [yieldOf] can only read that as one per attempt, the most optimistic number
     * there is, so as an alternative it wins on a fiction: the husk out-planned the rabbit's
     * honest 0.1. As the *only* way to get an item it is still a way, and stays.
     *
     * A filter rather than a price, for the same reason the feasibility guard is one: there is no
     * honest number to put on "sometimes". An item whose known sources all fail to price falls back
     * to the unknown ones ([unknownYieldAllowed]), so the filter can hide a worse route but never
     * the only one.
     */
    private fun preferredSources(item: MinecraftId): Set<SourceNode> =
        if (item.id in unknownYieldAllowed) feasibleSources(item) else knownYieldSources(item)

    /** [preferredSources] once the relaxation has decided which items fall back. */
    private fun chosenSources(item: MinecraftId): Set<SourceNode> {
        cost
        return preferredSources(item)
    }

    /** The feasible sources of known yield, or all of them when none has one. */
    private fun knownYieldSources(item: MinecraftId): Set<SourceNode> =
        preferenceMemo.getOrPut(item.id) {
            val feasible = feasibleSources(item)
            val node = graph.getItemNode(item)
            val known = feasible.filterTo(LinkedHashSet()) { node == null || !graph.isYieldUnknown(it, node) }
            known.ifEmpty { feasible }
        }

    private val preferenceMemo = HashMap<String, Set<SourceNode>>()

    /**
     * Items whose known sources all came out unreachable, so the relaxation let their unknown-yield
     * sources back in ([relax]). Feasibility answers "yes" for any tag, so a recipe can look
     * possible and still never price; it must not hide the drop that does.
     */
    private val unknownYieldAllowed = HashSet<String>()

    /**
     * Is there any chain that produces [candidate] without passing through [avoidId]?
     *
     * Mirrors [PlanSelector.acquirable]. A tag answers true — it stands for a decision not yet
     * made, and the selector treats it the same way, so rejecting a candidate for depending on
     * an unanswered question would make the two models disagree about possibility rather than
     * cost. The provisional `false` written before recursing is what cuts cycles below this
     * item on the current walk.
     */
    private fun acquirableAvoiding(
        candidate: MinecraftId,
        avoidId: String,
        memo: MutableMap<String, Boolean>,
    ): Boolean {
        if (candidate.id == avoidId) return false
        if (candidate.id in supplied) return true
        if (candidate is MinecraftTag) return true
        memo[candidate.id]?.let { return it }

        memo[candidate.id] = false
        val usable = graph.getSourcesForItem(candidate).any { source ->
            graph.getRequiredItems(source).all { acquirableAvoiding(it.item, avoidId, memo) }
        }
        memo[candidate.id] = usable
        return usable
    }

    /** Minutes per unit of [item] obtained through [source], given the settled costs. */
    fun costOf(source: SourceNode, item: MinecraftId): Double = costOf(source, item, cost)

    private fun costOf(source: SourceNode, item: MinecraftId, c: Map<String, Double>): Double {
        val itemNode = graph.getItemNode(item) ?: return UNREACHABLE
        val out = yieldOf(source, item)
        if (out <= 0.0) return UNREACHABLE

        // Breaking the block you placed is not a source of the item — it is the item back,
        // minus the work of placing it. Costing it as "the item, plus the effort of breaking
        // it" makes it strictly worse than however you got the item, so it can never win.
        // The old model needed a 200-point penalty to say the same thing.
        //
        // But only when there is another way to get the item ([hasAnotherWay]). Breaking an
        // acacia log *is* how you get an acacia log, and treating its own loot as circular
        // prices the honest raw gather at infinity — the first run of this model without the
        // gate proved it: acacia_log came out at 25.7 minutes and lost to a chest. The gate is
        // not scaffolding around a weak score — it is a fact about the graph, and it survives
        // the change of model. A pot needs no sibling ([isRecollection]).
        if (isRecollection(item, source, hasAnotherWay(item))) {
            val own = c[item.id] ?: UNREACHABLE
            return if (own >= UNREACHABLE) UNREACHABLE else own + boundEffort.of(source)
        }

        manufacturedBlockCost(source, item, out, c)?.let { return it }

        var total = boundEffort.of(source) / out
        for (requirement in graph.getRequiredItems(source)) {
            val each = c[requirement.itemId] ?: UNREACHABLE
            if (each >= UNREACHABLE) return UNREACHABLE
            val needed = graph.getRequiredQuantity(source, requirement).coerceAtLeast(1)
            total += (needed / out) * each
        }
        return if (total >= UNREACHABLE) UNREACHABLE else total
    }

    /**
     * [app.mcorg.engine.plan.hasAnotherWay] over the graph, cached — it is asked inside the
     * relaxation, once per self-block source per pass. [PlanSelector.acquirable] asks the same
     * function, so the two answer the circularity question the same way and their
     * disagreements are about cost rather than about that.
     */
    private fun hasAnotherWay(item: MinecraftId): Boolean = anotherWayMemo.getOrPut(item.id) {
        hasAnotherWay(item, graph.getSourcesForItem(item))
    }

    private val anotherWayMemo = HashMap<String, Boolean>()

    /**
     * Breaking a block that had to be **built**, to get an ingredient back out of it —
     * priced as the block, because that is what it cost.
     *
     * The self-block-loot branch above catches breaking the item's own placed form. This
     * catches the other shape, where the block and the item are different things:
     *
     * ```
     * soul_soil  0.05 min  via block  blocks/soul_campfire.json
     * ```
     *
     * A loot source consumes nothing, so the model paid nothing for the soul campfire —
     * and a soul campfire costs a soul sand, three sticks and three logs. Breaking one for
     * the soul soil back is a real if pointless thing to do; doing it *for free* is what
     * made it win.
     *
     * ## Why the structure snapshot decides this and a "is it craftable" test alone cannot
     *
     * Most craftable blocks also generate: campfires are in villages, bookshelves in
     * village libraries. Breaking one you *found* is free of its recipe, and that is a
     * genuine route — so charging construction whenever a recipe exists would price the
     * village campfire as though you had built it. The block must be craftable **and**
     * placed by no structure template for its construction to be the only way to have one.
     *
     * The converse error is the one MCO-501 opened with. An ender chest is craftable and
     * generates (End city ships), so this branch leaves it alone and its price comes from
     * the End city instead — which is the honest reason it loses, rather than a rule
     * asserting the route does not exist.
     *
     * Returns null when the source is not that shape, leaving the ordinary sum in charge.
     */
    private fun manufacturedBlockCost(
        source: SourceNode,
        item: MinecraftId,
        out: Double,
        c: Map<String, Double>,
    ): Double? {
        val blockId = source.lootedBlockId() ?: return null
        // The item's own placed form is the branch above; this is only the other case.
        if (blockId == item.id) return null
        if (StructureDensity.setsContaining(blockId).isNotEmpty()) return null
        if (!isBuiltOnly(blockId)) return null

        val blockCost = c[blockId] ?: UNREACHABLE
        if (blockCost >= UNREACHABLE) return UNREACHABLE
        return (blockCost + boundEffort.of(source)) / out
    }

    /**
     * Can this block only be had by making it? Cached — [ItemSourceGraph.getItemNodesByStringId]
     * is a linear scan over every node, and this is asked inside the relaxation.
     */
    private fun isBuiltOnly(blockId: String): Boolean = builtOnlyMemo.getOrPut(blockId) {
        val nodes = graph.getItemNodesByStringId(blockId)
        if (nodes.isEmpty()) return@getOrPut false
        val sources = nodes.flatMap { graph.getSourcesForItem(it.item) }
        sources.isNotEmpty() && sources.any { it.sourceType.isConstructive() }
    }

    private val builtOnlyMemo = HashMap<String, Boolean>()

    /**
     * Units of [item] produced per attempt at [source].
     *
     * Expected yield leads where the data has it, because that is the honest per-attempt
     * figure for a drop — a witch gives 0.33 sticks, so a stick is three witches. Recipes
     * carry a produced quantity instead (one log, four planks). Anything with neither is one
     * per attempt, which is the right default for a source that simply hands you the thing.
     */
    private fun yieldOf(source: SourceNode, item: MinecraftId): Double {
        val node = graph.getItemNode(item) ?: return 0.0
        graph.getExpectedYield(source, node)?.let { if (it > 0.0) return it }
        return graph.getProducedQuantity(source, node).coerceAtLeast(1).toDouble()
    }

    private fun relax(): Map<String, Double> {
        val c = HashMap<String, Double>()
        val items = itemOrder ?: graph.getAllItems().toList()
        for (node in items) c[node.item.id] = if (node.item.id in supplied) 0.0 else UNREACHABLE

        repeat(maxPasses) { pass ->
            passes = pass + 1
            var changed = false
            for (node in items) {
                val item = node.item
                if (item.id in supplied) continue

                val relaxed = if (item is MinecraftTag) {
                    // A tag is the decision, not a step: it costs exactly what the member the
                    // user would pick costs, which is the cheapest one.
                    item.content.minOfOrNull { c[it.id] ?: UNREACHABLE } ?: UNREACHABLE
                } else {
                    preferredSources(item)
                        .minOfOrNull { costOf(it, item, c) } ?: UNREACHABLE
                }

                if (relaxed < (c[item.id] ?: UNREACHABLE)) {
                    c[item.id] = relaxed
                    changed = true
                }
            }
            if (!changed) {
                // Settled on known yields. An item none of them could price falls back to its
                // unknown-yield sources, and the relaxation continues: costs only fall from
                // UNREACHABLE, so nothing already settled moves except through it.
                val fallback = items.map { it.item }.filter { item ->
                    item !is MinecraftTag && item.id !in supplied && item.id !in unknownYieldAllowed &&
                        (c[item.id] ?: UNREACHABLE) >= UNREACHABLE &&
                        feasibleSources(item).size > knownYieldSources(item).size
                }
                if (fallback.isEmpty()) {
                    settled = true
                    return c
                }
                fallback.forEach { unknownYieldAllowed.add(it.id) }
            }
        }
        return c
    }

    companion object {
        /** Not "expensive" — genuinely no finite chain. Kept well below MAX so sums cannot overflow. */
        const val UNREACHABLE = 1e9

        /**
         * How close two costs must be to count as the same. Floating-point summation over a
         * chain does not give bit-identical results for two genuinely equal routes, so an
         * exact `==` would leave the tie-break unreachable for the cases that need it. Kept
         * relative and tiny — a 1e-9 window cannot swallow a real difference, since the
         * smallest one in the table (0.05/6 against 0.05/4) is seven orders of magnitude
         * larger.
         */
        private const val TIE_EPSILON = 1e-9
    }
}

/**
 * Minutes of player time per *attempt* at a source of this type — one craft, one furnace
 * slot, one mob killed, one chest found.
 *
 * These are the model's only felt numbers, and they are deliberately all in one place, in one
 * unit, so that disagreeing with a selection means disagreeing with a duration rather than
 * with the gap between two point values. They are first estimates: the point of the sketch is
 * to see which selections they move, not to be right yet.
 */
class EffortTable(
    private val minutes: Map<String, Double>,
    /** For a type not named below — treated as ordinary manual work rather than free. */
    val default: Double = 1.0,
    /**
     * False prices every source of a type alike, as this table did before MCO-494. Kept so the
     * two grains can be diffed against each other in one run: a net change in agreement hides
     * how many items actually moved, and in both directions.
     */
    private val perSource: Boolean = true,
    /**
     * Block ids that a player could *make* — supplied by [UnitCostModel] from the graph,
     * because the table itself knows nothing about recipes.
     *
     * This is the gate on the structure half of [findFactor], and it is load-bearing. A
     * structure template names every block it places, which is not the same as the blocks
     * it *gates*: a village is built out of cobblestone, sand, dirt and oak logs. Pricing
     * a block by the village that contains it is only right when finding one there is an
     * alternative to making it. When you cannot make it, it is terrain, and terrain is
     * what the type's own number and `BLOCK_FINDING` already price.
     *
     * Measured, without this gate: cobblestone 0.05 -> 0.43 min, sand 0.05 -> 0.43, oak_log
     * 0.05 -> 0.62, and dirt rerouted to breaking mycelium. Empty means "ask no structure
     * questions", which is the pre-MCO-501 behaviour and what every test fixture gets.
     */
    private val craftableBlocks: Set<String> = emptySet(),
) {
    /**
     * Minutes per attempt at this particular source.
     *
     * **The type sets the price of the action; the source sets the price of reaching it**
     * (MCO-494). Both halves are real and only the first was modelled: one number covered 995
     * block-loot sources on 1.21.4, so mining dirt, emerald ore and ancient debris all cost
     * 0.05 minutes. The model then reasoned impeccably from a premise that is plainly false.
     *
     * The symptom in the calibration sweep was that the load-bearing values had **no plateau** —
     * every one of block, crafting, chest and entity moved 5–12 selections for ±0.01, with no
     * stable region anywhere in their range. A parameter with no plateau is one being asked to
     * stand for something it cannot represent: there is no correct value for "the cost of mining
     * a block", because that is not one quantity.
     *
     * Splitting it does not make the table bigger in the way that matters. [FINDING] is short
     * enough to read in one screen and every line is a claim about the game a player can call
     * wrong, which is the property the whole cost model exists to have. What it must not become
     * is a constant per item — that is the eight-constant scorer again, wearing minutes.
     */
    fun of(source: SourceNode): Double {
        if (!perSource) return of(source.sourceType)
        // A mob's trip is minutes of travel, added rather than multiplied in, so sweeping the
        // kill does not resize the journey — and an action of zero leaves the trip standing
        // rather than dividing by it.
        val trip = tripOf(source)?.let { it.tripMinutes / it.perTrip } ?: 0.0
        return of(source.sourceType) * findFactor(source) + trip + chargedCreeperMinutes(source)
    }

    /**
     * What a head from a charged creeper's blast costs on top of the mob it blew up — zero for
     * every other source.
     *
     * `charged_creeper/<mob>.json` is keyed on its stem like any entity table, so it already
     * pays for reaching and fighting `<mob>`. What it did not pay for was the creeper: it was
     * priced as one ordinary kill that always drops a head, so a wither skeleton skull cost one
     * fortress kill that way, against forty the honest way (MCO-842).
     *
     * `charged_creeper/root.json` is the table that dispatches to the per-mob ones, so it lists
     * every head with nothing to say which mob it came from. It is not priced at all: the
     * per-mob tables carry the same heads with the mob attached.
     *
     * Public, like [tripOf], so a diagnostic can print it as its own line rather than folded
     * into a multiplier nobody can argue with.
     */
    fun chargedCreeperMinutes(source: SourceNode): Double {
        if (source.sourceType != SourceType.LootTypes.ENTITY) return 0.0
        if (!source.filename.startsWith(CHARGED_CREEPER_PREFIX)) return 0.0
        val stem = source.filename.substringAfterLast('/').substringBeforeLast('.')
        if (stem == "root") return UnitCostModel.UNREACHABLE
        val transport = if (stem in NETHER_MOBS) NETHER_MOB_TO_OVERWORLD else 0.0
        return THUNDERSTORM_WAIT + LIGHTNING_ROD_SETUP + of(SourceType.LootTypes.ENTITY) * DANGEROUS + transport
    }

    /** The action alone, with nothing said about reaching it. Kept for sweeps and tests. */
    fun of(type: SourceType): Double = minutes[type.id] ?: default

    /**
     * How much dearer this particular source is than the bare action — see the companion's
     * curated tables, and [craftableBlocks] for the one part that needs the graph.
     */
    internal fun findFactor(source: SourceNode): Double {
        val stem = source.filename.substringAfterLast('/').substringBeforeLast('.')
        return when {
            // Traders per unit bought from this trade. The type's number is the wait for any trader.
            source.sourceType == SourceType.TradeTypes.WANDERING_TRADER ->
                WanderingTraderTrades.visitsPerTransaction(source.filename)
            source.sourceType.isTrade() -> tradeLevelFactor(source.filename)
            source.sourceType == SourceType.LootTypes.CHEST ->
                CHEST_FINDING.firstOrNull { source.filename.contains(it.first) }?.second ?: 1.0
            source.sourceType == SourceType.LootTypes.BLOCK ->
                BLOCK_FINDING[stem]
                    ?: structureFindFactor(stem).takeIf { "minecraft:$stem" in craftableBlocks }
                    ?: 1.0
            // The fight only. A [Trip]'s journey is minutes, not a multiple of the action, and
            // [of] adds it.
            source.sourceType == SourceType.LootTypes.ENTITY -> ENTITY_FINDING[stem]?.fight ?: 1.0
            source.sourceType == SourceType.LootTypes.GIFT -> GIFT_FINDING[stem] ?: 1.0
            else -> 1.0
        }
    }

    /**
     * The trip a mob is reached by, or null for anything that is not a mob reached by one.
     *
     * A kill and a right-click pay the same trip (MCO-853): catching a pufferfish in a bucket is
     * the same journey to a warm ocean as killing one. Only the kill pays the fight — an
     * interaction's [findFactor] is 1.0 — because putting a bucket over a fish is not a fight.
     *
     * Public so a diagnostic can print a mob's price as its parts — "a fight of 2 plus a
     * nine-minute trip shared by 32 kills" says three things a player can check, where one
     * blended multiplier says none.
     */
    fun tripOf(source: SourceNode): Trip? {
        if (!perSource) return null
        val stem = source.filename.substringAfterLast('/').substringBeforeLast('.')
        val mob = when (source.sourceType) {
            SourceType.LootTypes.ENTITY -> stem
            SourceType.LootTypes.ENTITY_INTERACT -> interactedMob(stem)
            else -> null
        } ?: return null
        return ENTITY_FINDING[mob] as? Trip
    }

    /** A copy that knows which blocks can be made — see [craftableBlocks]. */
    fun withCraftableBlocks(blocks: Set<String>): EffortTable =
        EffortTable(minutes, default, perSource, blocks)

    fun with(type: SourceType, value: Double): EffortTable =
        EffortTable(minutes + (type.id to value), default, perSource, craftableBlocks)

    /** The same numbers at the old grain — one price per source type. */
    fun typeOnly(): EffortTable = EffortTable(minutes, default, perSource = false, craftableBlocks)

    companion object {

        /*
         * How much dearer a particular source is than the bare action, because of what it
         * takes to *reach* it — the tables below, read by [EffortTable.findFactor]. 1.0
         * means the type's number already tells the truth.
         *
         * Five things are keyed here, and nothing else is:
         *
         * 1. **Ore and debris.** Mining is quick; finding is not. `blocks/dirt.json` and
         *    `blocks/ancient_debris.json` are the same swing of the same pickaxe and nothing in
         *    Mojang's data separates them — hardness and tool tier are not ingested, and the
         *    thing that actually matters here is *availability*, which is not in the data at
         *    all. So this half is curated rather than derived, deliberately, and it is the part
         *    to distrust first. Every entry is a claim about how long a vein takes to find.
         * 2. **Chest tier.** A village chest and an ancient-city chest are not the same errand.
         *    The base chest number is an ordinary structure; this scales the two ends.
         * 3. **Trade level**, read from the source filename (`cleric/5/…`). A master trade costs
         *    a great deal of trading to unlock and a novice trade costs nothing, and the level
         *    is the one distinguishing fact the data *does* carry — no curation needed, which
         *    is why it is the most trustworthy line here.
         * 4. **Structure gating** (MCO-501), derived: how rare the structure a craftable block
         *    is found in happens to be. See [structureFindFactor].
         * 5. **Which trade a wandering trader offers** (MCO-850), derived:
         *    `1 / (chance x max_uses)`, the traders it takes per unit when you buy all a trader
         *    offers. See [WanderingTraderTrades].
         *
         * Everything else is 1.0. That is the point: the list is short enough to argue with.
         */

        /**
         * What it costs to reach a block that only exists inside a structure — derived from
         * [StructureDensity], not curated per block.
         *
         * Returns null for a block no structure template places, which leaves the caller's
         * `?: 1.0` in charge and is exactly the behaviour every block had before MCO-501.
         *
         * ```
         * factor = densityRatio(set) * ACCESS[set] * VILLAGE_TRIP / BLOCKS_PER_VISIT
         * ```
         *
         * taking the **cheapest** structure that places the block, because a player takes the
         * easiest route and this is a min over routes like every other cost here.
         *
         * The three curated inputs are named separately on purpose: each is a different kind
         * of claim, and lumping them into one tuned constant is how the old scorer's eight
         * constants came to be uninterpretable.
         */
        internal fun structureFindFactor(blockStem: String): Double? {
            val blockId = "minecraft:$blockStem"
            return StructureDensity.setsContaining(blockId)
                .minOfOrNull { set ->
                    val perVisit = StructureDensity.blocksPerVisit(blockId, set)
                        ?.toDouble() ?: DEFAULT_BLOCKS_PER_VISIT
                    structureTrips(set) * VILLAGE_TRIP / perVisit
                }
        }

        /**
         * One visit to a structure, in village trips: how rare it is times how hard it is to
         * reach. The single definition of "a trip there", shared by the blocks a structure
         * holds and the mobs that live in it (MCO-564), so a fortress costs the same journey
         * whether you came for its nether bricks or its blazes.
         */
        private fun structureTrips(set: String): Double =
            StructureDensity.densityRatio(set) * (STRUCTURE_ACCESS[set] ?: 1.0)

        /**
         * A trip to a village, in minutes. Five, which is the one number here a player can
         * check against their own experience, and the scale of every structure and mob trip:
         * each is priced as a multiple of "go and find a village". The mob side adds it to a
         * kill in minutes, because a kill is a fight worth pricing in its own right.
         */
        private const val VILLAGE_TRIP_MINUTES = 5.0

        /** The block action [EffortTable.DEFAULT] prices a swing at, which [VILLAGE_TRIP] counts in. */
        private const val BLOCK_SWING_MINUTES = 0.05

        /**
         * The same trip in 3-second block swings, for block loot, whose structure factor is a
         * multiple of the swing because a swing is all the action is. Derived, so editing the
         * trip moves both sides together. A *sweep* of the block action still resizes the block
         * side's trips and not the mobs' — the block half keeps its swing units, as every
         * `BLOCK_FINDING` entry does.
         */
        private const val VILLAGE_TRIP = VILLAGE_TRIP_MINUTES / BLOCK_SWING_MINUTES

        /**
         * How many of a block one visit yields, when the templates do not say (MCO-513).
         *
         * This was a flat eight for **every** block in every structure, and was described here
         * as the crudest number in the file. It is now the fallback rather than the rule:
         * [StructureDensity.blocksPerVisit] counts the block's placements in the templates, so
         * a village campfire is 1, an End city's ender chest is 1, a village library's
         * bookshelves are 11 and a woodland mansion's are 180 — where all four used to be 8.
         *
         * The eight still applies to blocks the templates cannot count, which is not a small
         * set: the seven structures generated in code rather than from templates place nothing
         * countable, so a stronghold library's bookshelves — the case a reader most expects
         * this to fix — keep the default.
         *
         * **It does not address demand, and counting did not change that.** One lectern for a
         * trading hall, fifteen bookshelves for an enchanting setup and five hundred for a
         * library are three different answers, and a per-unit cost still gives one. A plan
         * needing 500 bookshelves now prices each at a 180th of a mansion trip instead of an
         * eighth of one, and still says "go to a mansion". That is the amortised-setup shape
         * MCO-490 measured and left alone; counting makes the small case right and leaves the
         * large case exactly as wrong as it was.
         */
        private const val DEFAULT_BLOCKS_PER_VISIT = 8.0

        /**
         * How much dearer than a village trip it is to *reach* a structure, by class.
         *
         * Density says how rare a structure is and this says how hard it is to get to; only
         * the first is in Mojang's data. The split matters because the two disagree sharply —
         * buried treasure is the densest structure in the game (100 chunks against a
         * village's 1156) and needs a map from a shipwreck before it can be found at all.
         *
         * Five classes rather than twenty entries, so each line is a question with an
         * arguable answer ("is the Nether worth four village trips?") instead of a per-
         * structure feel. Anything unlisted is 1.0 — an ordinary overworld surface errand.
         */
        private val STRUCTURE_ACCESS: Map<String, Double> = buildMap {
            // Overworld, underground: a descent, and in the ancient city's case to y-50.
            for (s in listOf("ancient_cities", "mineshafts", "strongholds")) put(s, 2.0)
            // Ocean: a boat, and then holding your breath.
            for (s in listOf("shipwrecks", "ocean_ruins", "ocean_monuments")) put(s, 2.0)
            // The map comes from a shipwreck, so the treasure costs the shipwreck too.
            put("buried_treasures", 3.0)
            // Nether: a portal's worth of obsidian, then a hostile dimension.
            for (s in listOf("nether_complexes", "nether_fossils")) put(s, NETHER_TRIPS)
            // The End: the dragon, then a void crossing to the outer islands.
            put("end_cities", 20.0)
        }

        /** Getting into the Nether, in village trips. Shared with the mobs that live there. */
        private const val NETHER_TRIPS = 4.0

        /**
         * Minutes of searching per block mined, expressed as a multiple of the 3-second swing.
         * Numbers are deliberately round: they are estimates of an unmodelled quantity, and
         * false precision would only invite tuning them until the suite went green.
         *
         * **Curated, and it wins over the derived structure factor above.** Not an oversight:
         * this table is about blocks that occur as *terrain* — ore veins, and obsidian at a
         * lava lake — which no structure template mentions and no worldgen JSON describes. A
         * block in both is one you can find without the structure, so the cheaper route is
         * the honest one.
         */
        private val BLOCK_FINDING: Map<String, Double> = buildMap {
            // Strip-mining the nether roof for a handful of debris a session.
            put("ancient_debris", 160.0)          // ~8 min a block
            // Rare, biome-locked, single-block veins.
            for (ore in listOf("emerald_ore", "deepslate_emerald_ore")) put(ore, 60.0)   // ~3 min
            for (ore in listOf("diamond_ore", "deepslate_diamond_ore")) put(ore, 40.0)   // ~2 min
            // Common enough to meet while caving, but you are still looking for them.
            for (ore in listOf(
                "gold_ore", "deepslate_gold_ore", "nether_gold_ore",
                "lapis_ore", "deepslate_lapis_ore",
            )) put(ore, 8.0)                                                             // ~24 s
            for (ore in listOf(
                "iron_ore", "deepslate_iron_ore", "coal_ore", "deepslate_coal_ore",
                "copper_ore", "deepslate_copper_ore", "redstone_ore", "deepslate_redstone_ore",
            )) put(ore, 6.0)                                                             // ~18 s
            // Not scarce, but a diamond pickaxe and a slow break, at a lava pool you made.
            put("obsidian", 4.0)                                                         // ~12 s

            // Not terrain at all, and the one block here whose "finding" is a fight (MCO-564). A
            // wither rose is *placed* where a Wither kills a mob, so breaking the block is how
            // it is collected — but the block only exists because you summoned a Wither: three
            // wither-skeleton skulls at ~2.5% a kill, about six hours of fortress at
            // `ENTITY_FINDING`'s ~3 minutes a kill, divided over the twenty-odd mobs it kills
            // before you kill it. No loot table records the mechanic, so it was priced as the
            // swing alone, three seconds a rose. A trapped-Wither farm is far cheaper per rose,
            // and is a farm. Written down rather than derived from the skeleton's price, like
            // every entry here; move it with that price.
            put("wither_rose", 360.0)                                                    // ~18 min
        }

        /**
         * The same correction on the other side of the graph, and it is not optional.
         *
         * Pricing block *finding* while leaving every mob at a flat half-minute made the model
         * say "kill vindicators" for emeralds, because emerald ore had just become honest about
         * being rare while a raid mob was still priced like a cow standing in a field. Fixing
         * one side of an asymmetry turns the other side's falsehood into the deciding one — so
         * the two halves have to land together or not at all.
         *
         * Passive animals are the baseline: they are what the type's number was written for.
         *
         * ## A kill is a fight, and reaching the mob is a trip (MCO-564)
         *
         * This table used to hold one multiplier per mob and charge it on **every kill**, so
         * every prismarine shard paid for its own journey to an ocean monument: ten minutes a
         * shard, fourteen hours for the 85 a modest build needs. Reaching a monument is one trip;
         * once there, the guardians keep coming. Block loot already priced a structure that way —
         * one visit divided over what the visit yields — and the mob side now does the same:
         *
         * ```
         * minutes per kill = action * fight  +  trip minutes / kills per trip
         * ```
         *
         * - **fight** is how much more than a cow in a field one kill is, *once you are there*:
         *   a zombie fights back, a ghast floats over lava.
         * - **trip** is the journey, in village trips, and for a mob that lives in a structure it
         *   is the *same* number its blocks pay ([structureTrips]) — density from the jar, access
         *   from [STRUCTURE_ACCESS]. A fortress is one errand whether you came for its nether
         *   bricks or its blazes. Charged per kill, the mob and structure scales could not share
         *   a base; split out of the kill, they do.
         * - **kills per trip** is the curated half, and every entry is a claim a player can call
         *   wrong: three elder guardians to a monument, a dozen shulkers to an End city. For a
         *   mob that respawns it is a sitting's worth, not a limit.
         *
         * Like [DEFAULT_BLOCKS_PER_VISIT], this does not see demand: one shard still pays a
         * thirty-second of the trip, which understates a plan that needs exactly one. That is
         * the amortised-setup question MCO-490 measured and left to the assembled plan.
         *
         * ## The tiers are named, and that is load-bearing
         *
         * Every entry picks one of the constants below rather than spelling a number. Six mobs
         * at one fight tier are not six coincidences — they share a *reason*, and naming it means
         * revising the reason moves all of them, which is the only way this stays coherent as
         * entries are added. It also stops the drift where someone nudges `blaze` to 12 and
         * leaves `strider` at 10 for no reason anybody wrote down.
         */
        sealed interface Hunt {
            /** Kills cost this many times the bare action, once you are where the mob is. */
            val fight: Double
        }

        /** It comes to you, or the wait is the whole cost. Nothing to travel to. */
        private data class Encounter(override val fight: Double) : Hunt

        /** A journey of [tripMinutes], shared by the [perTrip] kills made on it. */
        data class Trip(
            val tripMinutes: Double,
            val perTrip: Double,
            override val fight: Double,
        ) : Hunt

        /**
         * A mob that lives in a structure pays that structure's trip.
         *
         * [share] is for a structure set that places more than one structure, when the mob lives
         * in only one of them. `nether_complexes` is fortresses and bastions at weights 2 and 3
         * (`worldgen/structure_set/nether_complexes.json`), and blazes and wither skeletons spawn
         * only in the fortress: two complexes in five. The set's density alone priced the trip to
         * a fortress below the trip into the Nether at all.
         */
        private fun inStructure(set: String, perTrip: Double, fight: Double, share: Double = 1.0) =
            Trip(structureTrips(set) / share * VILLAGE_TRIP_MINUTES, perTrip, fight)

        /** Fortresses' share of `nether_complexes`, by the structure set's weights (2 of 5). */
        private const val FORTRESS_SHARE = 2.0 / 5.0

        private fun inBiome(villageTrips: Double, perTrip: Double, fight: Double) =
            Trip(villageTrips * VILLAGE_TRIP_MINUTES, perTrip, fight)

        // ── Fight: one kill, once you are there ──────────────────────────────

        /** An animal. What the type's number was written for. */
        private const val PASSIVE = 1.0

        /** They come to you; the cost is the fight, not the journey. */
        private const val COMMON_HOSTILE = 1.5

        /** Hits back hard, or has to be fought on its own ground: a spawner, a golem. */
        private const val TOUGH = 2.0

        /** Everywhere, but it takes a while and it teleports. */
        private const val ENDERMAN = 3.0

        /** Floats over lava, throws potions, or gives you mining fatigue first. */
        private const val DANGEROUS = 3.0

        /** Not a place but a wait, or a thing you build: three sleepless nights, a snow golem. */
        private const val WAIT_OR_BUILD = 5.0

        /** Not a fight anyone takes for loot. */
        private const val LETHAL = 100.0

        /** Summoned or fought once, at the cost of everything it took to get there. */
        private const val BOSS = 200.0

        // ── Trip: biomes, which the jar cannot place (MCO-525), in village trips ──

        /** A biome you pass through anyway: snowy plains, a savanna plateau. */
        private const val NEARBY_BIOME = 1.0

        /** A biome you have to set out for: a jungle. */
        private const val DISTANT_BIOME = 3.0

        /** One of the rarest biomes in the game: mushroom fields. */
        private const val RARE_BIOME = 10.0

        /**
         * A raid: an outpost for the captain's omen, then a village to bring it to. Both
         * halves are structures, so both come from the jar.
         */
        private val RAID_TRIPS: Double get() = structureTrips("pillager_outposts") + structureTrips("villages")

        // ── A charged creeper's blast: the only way to most mob heads ────────────

        private const val CHARGED_CREEPER_PREFIX = "charged_creeper/"

        /**
         * Minutes of play before the next thunderstorm, which is the only weather that charges a
         * creeper. A storm needs the rain and thunder timers on at once, each off for 10 min to
         * 2.5 h uniformly, which the wiki works out as 1.44% of the time and about nine hours of
         * play between storms (minecraft.wiki/w/Thunderstorm, read 2026-12-09). Paid per head:
         * one storm lasts 3–13 minutes, and lining a second creeper up in it is not the usual
         * case.
         */
        private const val THUNDERSTORM_WAIT = 540.0

        /** Building a lightning rod and penning a creeper beside it. Its three copper are noise. */
        private const val LIGHTNING_ROD_SETUP = 10.0

        /**
         * There is no weather in the Nether, so a Nether mob has to be brought to the Overworld
         * to be blown up: a minecart and a portal, about an hour to set up and a quarter of an
         * hour a mob after that. Priced per head as three heads' worth, a Wither's: (60 + 15 +
         * 15) / 3.
         */
        private const val NETHER_MOB_TO_OVERWORLD = 30.0

        /** The mobs with a charged-creeper head that never see weather where they live. */
        private val NETHER_MOBS = setOf("wither_skeleton", "piglin")

        private val ENTITY_FINDING: Map<String, Hunt> = buildMap {
            // Common hostiles: they come to you, but you fight them.
            for (m in listOf("zombie", "skeleton", "creeper", "spider", "husk", "drowned")) {
                put(m, Encounter(COMMON_HOSTILE))
            }
            put("enderman", Encounter(ENDERMAN))

            // Nether fortress: the same trip its nether bricks pay, shared by a sitting at the
            // spawner (blazes) or a lap of the walkways (wither skeletons).
            put("blaze", inStructure("nether_complexes", perTrip = 24.0, fight = COMMON_HOSTILE, share = FORTRESS_SHARE))
            put("wither_skeleton", inStructure("nether_complexes", perTrip = 16.0, fight = TOUGH, share = FORTRESS_SHARE))

            // The rest of the Nether lives in biomes, so the trip is the portal alone.
            put("magma_cube", inBiome(NETHER_TRIPS, perTrip = 16.0, fight = COMMON_HOSTILE))
            put("piglin", inBiome(NETHER_TRIPS, perTrip = 16.0, fight = COMMON_HOSTILE))
            put("zombified_piglin", inBiome(NETHER_TRIPS, perTrip = 32.0, fight = COMMON_HOSTILE))
            put("strider", inBiome(NETHER_TRIPS, perTrip = 8.0, fight = PASSIVE))
            put("hoglin", inBiome(NETHER_TRIPS, perTrip = 8.0, fight = TOUGH))
            put("ghast", inBiome(NETHER_TRIPS, perTrip = 4.0, fight = DANGEROUS))
            // A hoglin that wandered through a portal and turned. You do not meet many.
            put("zoglin", inBiome(NETHER_TRIPS, perTrip = 2.0, fight = TOUGH))

            // Ocean monument. Guardians respawn for as long as you stay; there are exactly
            // three elders and they never come back — which is why the elder no longer wins
            // prismarine shards on its file name, at the same one shard a kill.
            put("guardian", inStructure("ocean_monuments", perTrip = 32.0, fight = TOUGH))
            put("elder_guardian", inStructure("ocean_monuments", perTrip = 3.0, fight = DANGEROUS))

            // Woodland mansion: a dozen vindicators and a couple of evokers, a long way out.
            put("vindicator", inStructure("woodland_mansions", perTrip = 12.0, fight = COMMON_HOSTILE))
            put("evoker", inStructure("woodland_mansions", perTrip = 3.0, fight = TOUGH))
            // Pillagers garrison their outpost and keep spawning around it.
            put("pillager", inStructure("pillager_outposts", perTrip = 12.0, fight = COMMON_HOSTILE))
            // A ravager comes with a raid and nowhere else — two or so to a raid.
            put("ravager", Trip(RAID_TRIPS * VILLAGE_TRIP_MINUTES, perTrip = 2.0, fight = DANGEROUS))
            // A swamp hut spawns witches, slowly; they also turn up in the dark anywhere.
            put("witch", inStructure("swamp_huts", perTrip = 4.0, fight = DANGEROUS))
            // Never spawns in survival.
            put("illusioner", Encounter(LETHAL))

            put("shulker", inStructure("end_cities", perTrip = 12.0, fight = COMMON_HOSTILE))
            put("ender_dragon", Encounter(BOSS))

            // ── MCO-498: the half of this table that was never populated ────────────
            //
            // Everything above was written for *hostiles*, and the entries stop there — so
            // every mob that is hard to reach for some other reason sat at the passive-animal
            // baseline, which is the number written for a chicken. The question to ask down
            // the list is "would you meet this by walking around where you already are?", not
            // "is it hostile?". Swept against the 74 entity sources ingested for 1.21.4.

            // Mobs you had to *build* or find in a village. Priced at 1.0 an iron golem won iron
            // by 7% against smelting raw iron — the planner's advice for iron being to go and
            // kill the golems made of it. A village has about one. A wither costs three
            // wither-skeleton skulls at ~2.5% each, which is why it sits with the dragon.
            put("iron_golem", inStructure("villages", perTrip = 1.0, fight = TOUGH))
            put("snow_golem", Encounter(WAIT_OR_BUILD))
            put("wither", Encounter(BOSS))

            // Structure-gated hostiles, the same errand as the chest tables in CHEST_FINDING.
            // The warden is not a fight anyone wins for loot; it is priced to say so.
            put("warden", Encounter(LETHAL))
            put("breeze", inStructure("trial_chambers", perTrip = 6.0, fight = TOUGH))
            put("cave_spider", inStructure("mineshafts", perTrip = 16.0, fight = COMMON_HOSTILE))

            // Biome-gated animals. Common where they live and absent everywhere else, which
            // is exactly what ENTITY_FINDING exists to express and did not.
            //
            // `parrot` is the reason this group exists: feather resolved to parrots over
            // chickens at 0.33 against 0.50, purely on expected yield (1.5 against 1.0). Both
            // scored a flat 100 in the shipped scorer too, and "chicken" only won there
            // because it sorts before "parrot" — a correct answer produced by an alphabetical
            // tie-break rather than by anything either model knew.
            put("mooshroom", inBiome(RARE_BIOME, perTrip = 8.0, fight = PASSIVE))
            put("parrot", inBiome(DISTANT_BIOME, perTrip = 4.0, fight = PASSIVE))
            put("panda", inBiome(DISTANT_BIOME, perTrip = 4.0, fight = PASSIVE))
            put("polar_bear", inBiome(NEARBY_BIOME, perTrip = 4.0, fight = COMMON_HOSTILE))
            put("llama", inBiome(NEARBY_BIOME, perTrip = 4.0, fight = PASSIVE))
            put("phantom", Encounter(WAIT_OR_BUILD))

            // ── MCO-853: what a water bucket catches ───────────────────────────
            //
            // Written for `synthetic/bucket_<mob>.json`, which [tripOf] maps here. The kill side
            // of the four fish pays the same trip, which reprices raw fish (a pufferfish 0.5 ->
            // 2.4 min) without moving a selection on 1.21.11, 26.2 or 26.4. A bucket holds one fish and stacks to one, so
            // a trip is however many water buckets you brought.
            //
            // Cod and salmon are in every ocean and most rivers; tropical fish and pufferfish
            // only in warm and lukewarm oceans, which you set out for like a jungle.
            for (fish in listOf("cod", "salmon")) put(fish, inBiome(NEARBY_BIOME, perTrip = 16.0, fight = PASSIVE))
            for (fish in listOf("tropical_fish", "pufferfish")) put(fish, inBiome(DISTANT_BIOME, perTrip = 8.0, fight = PASSIVE))
            // Lush caves are underground and only under azalea trees, and axolotls spawn there in
            // the dark on clay — a biome to set out for and then to dig down to, a few at a time.
            put("axolotl", inBiome(DISTANT_BIOME, perTrip = 4.0, fight = PASSIVE))
            // Not caught wild but bred: frogs in a swamp, two slimeballs, then frogspawn that
            // hatches in 3.5–10 minutes into a clutch of two to six. The slimeballs are not
            // charged, the same as any breeding food.
            put("tadpole", Trip(NEARBY_BIOME * VILLAGE_TRIP_MINUTES + FROGSPAWN_HATCH_MINUTES, perTrip = 4.0, fight = PASSIVE))
        }

        /** Frogspawn's hatch time, the midpoint of the game's 3.5–10 minutes. */
        private const val FROGSPAWN_HATCH_MINUTES = 7.0

        /**
         * A chest is priced by the journey, and the journey is the **structure** — so this keys
         * on the path, not the filename.
         *
         * Keying on the exact stem was the first attempt and it was wrong in an instructive way:
         * pricing `reward_ominous` pushed five items onto `reward_ominous_unique`, a sibling
         * chest in the same room that had no entry. That is whack-a-mole, and a table that grows
         * one line per loot file is the per-item tuning this whole model exists to avoid. A
         * structure is one errand however many chests are in it.
         *
         * Ordered: the first path fragment that matches wins, so narrower entries lead.
         */
        private val CHEST_FINDING: List<Pair<String, Double>> = listOf(
            "ancient_city" to 3.0,
            "woodland_mansion" to 2.5,
            "end_city" to 2.5,
            "trial_chambers" to 2.5,
            "bastion" to 2.0,
            "stronghold" to 2.0,
            "buried_treasure" to 2.0,
            "shipwreck" to 1.5,
            // A village is the one structure you are probably already standing in.
            "village" to 0.5,
        )

        /**
         * The mob an `ENTITY_INTERACT` source is done to, from its synthetic filename (MCO-853):
         * `bucket_<mob>` for the buckets, and the three named entries from MCO-497. Null for an
         * interaction this does not know, which leaves it at the bare action.
         */
        internal fun interactedMob(stem: String): String? = when {
            stem.startsWith(BUCKET_PREFIX) -> stem.removePrefix(BUCKET_PREFIX)
            else -> INTERACTED_MOB[stem]
        }

        private const val BUCKET_PREFIX = "bucket_"

        private val INTERACTED_MOB: Map<String, String> = mapOf(
            "milk_cow" to "cow",
            "mooshroom_stew" to "mooshroom",
            "mooshroom_suspicious_stew" to "mooshroom",
        )

        /**
         * `GIFT` is the clearest case in the table for this split: it covers a villager's
         * post-raid present *and* a chicken laying an egg. Calibrated to ten minutes, which is
         * about right for the raid and absurd for the chicken — and the chicken is the one a
         * plan actually depends on. Priced back down to what standing near a chicken costs.
         */
        private val GIFT_FINDING: Map<String, Double> = mapOf(
            "chicken_lay" to 0.02,
        )

        /**
         * `…/cleric/5/emerald_to_bottle_o_enchanting.json` -> level 5. Unlocking a master
         * villager is most of what a master trade costs, and it is the only part of this the
         * data states outright rather than us guessing.
         */
        private fun tradeLevelFactor(filename: String): Double {
            val level = LEVEL_IN_PATH.find(filename)?.groupValues?.get(1)?.toIntOrNull() ?: return 1.0
            return when (level) {
                1 -> 1.0
                2 -> 1.5
                3 -> 2.0
                4 -> 3.0
                else -> 4.0
            }
        }

        private val LEVEL_IN_PATH = Regex("""/([1-5])/""")

        /**
         * Villager trading: **one minute per transaction**, and deliberately *not* the villager.
         *
         * It was three, described as "amortising the villager you had to set up" — and that is
         * the bug, not the rationale (MCO-524). Setting a villager up is a fixed cost paid once
         * per villager; amortising it over exactly one trade charges a trading hall's worth of
         * work to every single item bought from it. The consequence was that trades won **4
         * items in a 1522-item graph**, in a game where trading is one of the main ways players
         * get anything — `emerald` itself only tied with mining the rarest ore in the game.
         *
         * At one minute, trades win 11, and the list reads like Minecraft: chainmail and diamond
         * armour from an armorer, enchanted books from a librarian, experience bottles from a
         * cleric, bricks and chiselled stone from a mason, cooked chicken from a butcher, and
         * `emerald` from selling carrots to a level-1 farmer — which is how a player actually
         * gets emeralds. `fixes ok` at every swept value, so nothing known-good was being held up
         * by the old number.
         *
         * **The villager's setup is now simply unmodelled**, which is the same treatment every
         * other one-off setup gets today: nothing prices building a super smelter or a mob farm
         * either. That is a known gap, not an oversight — a fixed cost that does not divide per
         * item belongs to the assembled plan (MCO-493's conclusion), and there is no plan-level
         * fixed-cost concept yet. Do not re-amortise it into this number to compensate.
         *
         * **[WANDERING_TRADER] is a different animal: it is the wait for a trader, [TRADER_WAIT]
         * minutes.** Not a transaction price at all — no amount of setup makes a random trader
         * turn up sooner. Which trade that trader offers, and how many times it sells it, is the
         * source's half, `1 / (chance x max_uses)`, in [findFactor] (MCO-850). It was a flat
         * eight until then, and the sweep reported **no plateau** anywhere in its range: one
         * number was standing in for an availability that differs per trade. At eight the trader won fish buckets and a potion at 11–14 minutes,
         * for trades a player meets once in 8–16 traders.
         *
         * **One number per profession is defensible; one number per *level* is not.** Sweeping
         * all fourteen professions together over [0.25, 30] against 26.2.0 moves 98 selections
         * at the bottom and 11 at the top, so the constant is far from inert — but nothing in
         * the sweep distinguishes an armorer from a shepherd, and nothing about the game does
         * either. What does differ is trade *level*: `armorer/3/...`, `cleric/5/...` — the tier
         * is right there in the source filename, and a master-level trade costs a great deal
         * of trading to unlock while a novice trade costs nothing. Level-5 trades win items
         * today (experience bottles, tipped arrows) at the same price as level-1 ones. Effort
         * keyed by [SourceType] cannot express that; it is the clearest case in the table for
         * per-source effort rather than per-type.
         *
         * **And it decides nothing on the data anyone is planning against.** No version before
         * 26.1.0 has a single trade source ingested — 1.21.4, the version world 3 runs, has
         * zero of 2571 — so on every real project today this number and the shipped scorer's
         * untested trade rules are both dead code. Admissible [2, 5] on 26.2.0; the whole
         * range is inert on 1.21.4.
         *
         * That paragraph used to end by naming this constant "the only thing standing between
         * the planner and 'buy everything'", on the grounds that an emerald cost 0.05 minutes
         * because emerald ore was a block like any other. **Both halves are now stale.** Emerald
         * ore carries a x60 availability factor, so an emerald is priced in minutes rather than
         * seconds, and that is what brakes buying — not this number. Measured: at one minute per
         * transaction only 11 of 1127 items are won by a trade, so pricing a transaction
         * honestly does not open the floodgates. The brake is a correctly priced emerald.
         */
        private val TRADE_MINUTES: Map<String, Double> = listOf(
            SourceType.TradeTypes.ARMORER, SourceType.TradeTypes.BUTCHER,
            SourceType.TradeTypes.CARTOGRAPHER, SourceType.TradeTypes.CLERIC,
            SourceType.TradeTypes.FARMER, SourceType.TradeTypes.FISHERMAN,
            SourceType.TradeTypes.FLETCHER, SourceType.TradeTypes.LEATHERWORKER,
            SourceType.TradeTypes.LIBRARIAN, SourceType.TradeTypes.MASON,
            SourceType.TradeTypes.SHEPHERD, SourceType.TradeTypes.SMITH,
            SourceType.TradeTypes.TOOLSMITH, SourceType.TradeTypes.WEAPONSMITH,
        ).associate { it.id to 1.0 } + (SourceType.TradeTypes.WANDERING_TRADER.id to TRADER_WAIT)

        /**
         * Minutes of play until a wandering trader turns up: about 14 in-game days of 20 minutes.
         *
         * Read from `WanderingTraderSpawner` (26.4), since the spawn rule is code, not data. Once
         * an in-game day the spawner rolls `nextInt(100) <= chance`, where chance starts at 25 and
         * rises by 25 a day to at most 75, then passes a further 1-in-10 gate in `spawn()`; a
         * trader that spawns resets the chance to 25. That is 2.6%, 5.1% and then 7.6% a day,
         * 14.1 days on average. The wiki rounds the same rule to 2.5/5/7.5% and gets 14.3.
         * Only time with the world running counts, so this is play time, not calendar time.
         */
        internal const val TRADER_WAIT = 283.0

        /**
         * The first-guess table, written in one sitting before anything was measured. Kept
         * so the calibration can be read as a diff and re-measured against what it replaced
         * (`cost-diagnostics table=sketch`), not so anything should use it.
         */
        val SKETCH = EffortTable(
            mapOf(
                // Bench work: the action is instant, the cost is walking to the station.
                SourceType.RecipeTypes.CRAFTING_SHAPED.id to 0.05,
                SourceType.RecipeTypes.CRAFTING_SHAPELESS.id to 0.05,
                SourceType.RecipeTypes.CRAFTING_TRANSMUTE.id to 0.05,
                SourceType.RecipeTypes.CRAFTING_IMBUE.id to 0.05,
                SourceType.RecipeTypes.STONECUTTING.id to 0.05,
                SourceType.RecipeTypes.SMITHING_TRANSFORM.id to 0.2,

                // Furnaces are real time, and it is per item: 10s smelting, 5s blasting.
                SourceType.RecipeTypes.SMELTING.id to 0.17,
                SourceType.RecipeTypes.BLASTING.id to 0.08,
                SourceType.RecipeTypes.SMOKING.id to 0.08,
                SourceType.RecipeTypes.CAMPFIRE_COOKING.id to 0.5,

                // Mining a block you have found. The finding is not modelled — see the note
                // on structure loot below for why that asymmetry is the interesting one.
                SourceType.LootTypes.BLOCK.id to 0.05,
                SourceType.LootTypes.BLOCK_INTERACT.id to 0.05,
                SourceType.MechanicTypes.COLLECT.id to 0.05,
                SourceType.MechanicTypes.IN_WORLD_TRANSFORM.id to 0.1,

                // Killing something: find it, fight it.
                SourceType.LootTypes.ENTITY.id to 0.5,
                SourceType.LootTypes.ENTITY_INTERACT.id to 0.3,
                SourceType.LootTypes.SHEARING.id to 0.2,

                // Structure loot is the expensive thing the old model priced at 60 points and
                // could not express: a chest is not slow to open, it is slow to *reach*. This
                // is where trades and chests should stop beating a recipe, and the number that
                // most wants arguing about.
                SourceType.LootTypes.CHEST.id to 15.0,
                SourceType.LootTypes.ARCHAEOLOGY.id to 20.0,
                SourceType.LootTypes.EQUIPMENT.id to 5.0,
                SourceType.LootTypes.GIFT.id to 30.0,
                SourceType.LootTypes.FISHING.id to 2.0,
                SourceType.LootTypes.BARTER.id to 1.0,
            ) + TRADE_MINUTES,
        )

        /**
         * The calibrated table. Every value below was swept across its plausible range against
         * the real 1.21.4 graph (992 items with more than one source, world 3) with
         * `cost-diagnostics sweep`, and carries the range over which the graph's selections do
         * not change — the "admissible region". Where a value is inert (no selection anywhere
         * turns on it at any plausible value) it says so, because an inert number must not be
         * mistaken for a calibrated one.
         *
         * Three values moved from [SKETCH]: chest 15 -> 10, gift 30 -> 10, fishing 2 -> 1.
         * Everything else survived its own sweep unchanged.
         *
         * The rationale on each line is the point. A number a player can call wrong is worth
         * more than a number nobody can argue with.
         */
        val DEFAULT = EffortTable(
            mapOf(
                // --- Bench work: one operation at a station you walked to. ---
                // 3 seconds: open the table, place the pattern, take the output. LOAD-BEARING
                // through its *ratio* to stonecutting and to block loot, not on its own.
                // Admissible [0.01, 0.10]; above that agreement falls away fast (0.20 ->
                // 83.6%, 0.50 -> 80.6%) as stone variants go to the stonecutter wholesale, and
                // at 2.0 the `bowl` fix is lost. Agreement is *higher* at 0.01-0.02 (91.4%),
                // but lowering it is the same lever as raising stonecutting, and is declined
                // for the same reason — see the next entry.
                SourceType.RecipeTypes.CRAFTING_SHAPED.id to 0.05,
                SourceType.RecipeTypes.CRAFTING_SHAPELESS.id to 0.05,
                SourceType.RecipeTypes.CRAFTING_TRANSMUTE.id to 0.05,
                SourceType.RecipeTypes.CRAFTING_IMBUE.id to 0.05,
                // Deliberately equal to crafting: both are one shift-click at a block you
                // placed. THE most load-bearing number in the table — the largest single group
                // of disagreements with the shipped scorer (45 items) is decided here, and
                // agreement climbs to 92.3% at 0.20. It is left equal anyway: raising it buys
                // that agreement by telling a *resource planner* to craft stairs 6-in-4-out
                // instead of cutting them 1-in-1-out, which wastes a third of the stone. The
                // shipped scorer prefers crafting because a recipe's base is 95 and
                // stonecutting's is 90; agreeing with it here means agreeing with that bias,
                // not with the game. There is no plateau: every step over [0.01, 1.0] moves
                // 5-70 selections, so nothing here is safe to nudge unmeasured.
                SourceType.RecipeTypes.STONECUTTING.id to 0.05,
                // Inert: swept [0.05, 3.0], not one selection changes. Netherite upgrades are
                // the only smithing recipes and nothing else produces those items.
                SourceType.RecipeTypes.SMITHING_TRANSFORM.id to 0.2,

                // --- Furnaces: the only three numbers here taken from the game rather than
                // felt. Smelting is 10s per item, blasting and smoking exactly half that, and
                // campfire cooking 30s. LOAD-BEARING only as an *ordering*: blasting must not
                // cost more than smelting or `copper_ingot` stops blasting (holds at 0.17,
                // lost at 0.30; also lost if smelting drops to 0.05). Their absolute size is
                // inert — smelting moves at most 3 selections anywhere over [0.02, 2.0].
                SourceType.RecipeTypes.SMELTING.id to 0.17,
                SourceType.RecipeTypes.BLASTING.id to 0.08,
                SourceType.RecipeTypes.SMOKING.id to 0.08,
                SourceType.RecipeTypes.CAMPFIRE_COOKING.id to 0.5,
                // A brew is 20 seconds for up to three bottles, and one source is one brew of
                // three, so like the furnaces this is the game's number rather than a felt one
                // (MCO-568, signed off 2026-12-09). Inert: swept [0.05, 5] on 26.3.0, nothing
                // moves; brewing wins every potion it makes. The first item leaves it at 10 and
                // nine by 40, as chest loot catches up. No 1.x or 26.1-26.2 version has any
                // brewing sources, so it reads inert there for that reason too.
                SourceType.RecipeTypes.BREWING.id to 0.33,

                // --- Mining and collecting: a block you have already found. ---
                // 3 seconds: swing, pick up, step to the next one. LOAD-BEARING, and with no
                // plateau: every step over [0.02, 2.0] moves 8-64 selections. The fixes hold
                // over [0.02, 1.0] — 0.01 loses the wool fix, 2.0 loses copper — and from 0.5
                // upward raw materials start arriving by mob drop and bartering instead of
                // being mined, which is the wrong way round.
                // Note this one number covers all 995 block sources, so dirt and ancient
                // debris cost the same to mine — see the class docs on what that misses.
                SourceType.LootTypes.BLOCK.id to 0.05,
                // Inert: swept [0.01, 2.0]. One source in the whole graph (honey bottles).
                SourceType.LootTypes.BLOCK_INTERACT.id to 0.05,
                // Inert: swept [0.01, 2.0], one item moves at 0.10 (water, bucket vs ice).
                SourceType.MechanicTypes.COLLECT.id to 0.05,
                // Inert: swept [0.02, 2.0], nothing moves.
                SourceType.MechanicTypes.IN_WORLD_TRANSFORM.id to 0.1,

                // --- Mobs: find it, fight it, pick the drops up. ---
                // 30 seconds a kill. Admissible [0.25, 2.0]: at 0.10 killing sheep undercuts
                // shearing them and the 16-colour wool fix is lost, and from 5 upward mob
                // drops lose to structure loot, which is the wrong way round for anything
                // farmable. The flat middle is one point wide — [0.25, 1.0] moves one item.
                SourceType.LootTypes.ENTITY.id to 0.5,
                // Inert: swept [0.05, 5.0], nothing moves (no such sources in 1.21.4).
                SourceType.LootTypes.ENTITY_INTERACT.id to 0.3,
                // 12 seconds: walk up to the sheep, shear, collect. LOAD-BEARING at the top —
                // at 0.6 white wool goes back to crafting from string and the 16-colour fix
                // starts unravelling. Admissible [0.02, 0.40].
                SourceType.LootTypes.SHEARING.id to 0.2,

                // --- Structure loot: the number that decides how far a chest reaches. ---
                // Ten minutes to *reach* a chest: find the structure, travel, clear it. Sweep
                // (0.25 -> 120) says the flat region is [8, 10] and the region within one
                // selection of it is [5, 20]: below 5 the model starts
                // looting things you would make or mine (tnt, lodestone, arrows, paper, iron,
                // even coal and emerald at 0.5); above 25 it starts pushing genuinely
                // chest-shaped items onto worse routes (potions to fishing, splash potions to
                // bartering). It can never remove chests: 18 items — horse armour, banner
                // patterns, music discs, trial keys, enchanted golden apples — have no other
                // route at any price, so "never chosen" is not on the dial.
                SourceType.LootTypes.CHEST.id to 10.0,
                // Inert: swept [1, 90], nothing moves — the 0.04-0.25 expected yields already
                // multiply any value into last place. 20 minutes is one brushing expedition.
                SourceType.LootTypes.ARCHAEOLOGY.id to 20.0,
                // Inert: swept [0.5, 20]. Trial-chamber mob equipment; a fight, not a chest.
                SourceType.LootTypes.EQUIPMENT.id to 5.0,
                // Was 30. At 30 an egg costs more than looting one from a chest, which no
                // player would do — a chicken lays one for free. The type mixes a raid you
                // fight (hero-of-the-village gifts) with an animal you keep (chicken_lay,
                // armadillo_shed), and one number cannot be right for both; 10 prices the raid
                // roughly and the chicken far too dear. Admissible [5, 19]: below 5 a second
                // group of items starts arriving as gifts, above ~19 the egg goes back to a
                // chest. The real repair is per-source effort, not a better single value.
                SourceType.LootTypes.GIFT.id to 10.0,
                // Was 2. One minute of attention per catch — cast, wait 5-30s, reel, recast.
                // Nearly inert (flat over [1, 2], one item either side out to 20), and the
                // items it does decide are
                // distorted by an extraction bug rather than by this number: the fishing
                // sub-tables (treasure.json, junk.json) are ingested as standalone sources, so
                // a name tag reads as 1-in-6 per cast instead of 1-in-6 of the 5% treasure
                // roll. No value of this constant fixes that.
                SourceType.LootTypes.FISHING.id to 1.0,
                // One minute per barter: build the drop spot, toss the ingot, wait. The gold
                // you throw is not modelled as an input (loot sources consume nothing), so
                // this number carries it. Stable over [1, 10]; below 1 a few nether blocks
                // start arriving by barter.
                SourceType.LootTypes.BARTER.id to 1.0,
            ) + TRADE_MINUTES,
        )
    }
}
