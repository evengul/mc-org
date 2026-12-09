package app.mcorg.pipeline.resources

import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.engine.plan.GatheringPlan

/**
 * What is logged against each declared target, as far as the planner has already taken it off.
 *
 * The plan asks for a target net of what is logged ([GenerateGatheringPlanStep] plans
 * `required − collected`), so its downstream demand is for what is still to make: 10 chests with
 * 4 logged ask for the planks of 6. Every line, though, reads the item's whole logged count as
 * what it has. Paired with the net quantity that subtracted the logged part twice (MCO-629):
 * 500 logged of 6,055 read 5,055 left of 5,555.
 *
 * So a line's quantity is the plan's plus this: what the build needs of the item in all, with
 * what is logged subtracted once, by the reader. A derived line was always read that way.
 *
 * Capped at what was required: logging past a target leaves the plan's target out, and the
 * excess goes against the item's derived demand, which the plan still counts in full.
 */
internal object LoggedAgainstTargets {

    /** Item id → what the planner took off its target; absent when nothing was. Ignored rows are not targets. */
    fun of(items: List<ResourceGatheringItem>): Map<String, Long> =
        items.asSequence()
            .filter { !it.ignored && it.required > 0 && it.collected > 0 }
            .groupingBy { it.itemId }
            .fold(0L) { sum, it -> sum + minOf(it.collected, it.required) }

    /** [plan] with each target's logged part added back to its line, for readers that subtract what is logged. */
    fun addedBack(plan: GatheringPlan, logged: Map<String, Long>): GatheringPlan {
        if (logged.keys.none { it in plan.nodes }) return plan
        return GatheringPlan(
            nodes = plan.nodes.mapValues { (id, node) ->
                logged[id]?.let { node.copy(quantity = node.quantity + it) } ?: node
            },
            targets = plan.targets,
            roots = plan.roots,
            assumptions = plan.assumptions,
        )
    }
}
