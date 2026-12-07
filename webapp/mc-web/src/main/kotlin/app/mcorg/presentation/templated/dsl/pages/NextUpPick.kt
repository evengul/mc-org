package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.task.ActionTask
import app.mcorg.engine.plan.Activity
import app.mcorg.engine.plan.ActivityGroup
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.pipeline.resources.FarmRun
import app.mcorg.pipeline.task.PlanItem
import app.mcorg.pipeline.task.PlanOrder
import java.util.Locale

/**
 * "What do I do right now" (MCO-481).
 *
 * MCO-224 specced this as a lens; it is a widget instead, because the answer is worth having
 * *while* you work rather than somewhere you have to navigate to.
 *
 * Ordering:
 *
 * 1. **Leaves, biggest first.** A RAW_GATHER or SUPPLIED node has no inputs, so it is always
 *    something you can go and do right now — a trip to a farm or out into the world.
 * 2. **Then the rest, biggest first.**
 *
 * The engine's own list order was the obvious candidate for (1) and is wrong: it is topological
 * with ties broken by name, so its head is whatever sorts first alphabetically. Driven against
 * the real plan it suggested "1 Black Terracotta" and "2 Azure Bluet" — technically actionable,
 * useless as an answer to "what now".
 *
 * ## Decisions are not moves (MCO-504)
 *
 * This used to lead with up to two unanswered variant questions, on the reasoning that an
 * unpicked variant makes everything below it provisional. The reasoning is right and the
 * conclusion was wrong: it made the plan ask the same question in two places at once — here and
 * in "Needs attention", which lists every question ranked by the material it settles.
 *
 * Even's framing is the one that resolves it: *"what's next is mostly relevant AFTER the
 * questions have been answered. When those questions are there, they are the most important
 * thing."* So the two are sequential rather than parallel. While a question is open the page
 * shows the questions and nothing else claims to know what is next; the widget is suppressed by
 * its caller (see `gatheringPlannerContent`), which is also why nothing here needs to render a
 * picker any more.
 *
 * That withdraws MCO-482's inline picker, and keeps what MCO-482 was actually for: a decision is
 * answerable where it is named. It is now named in exactly one place.
 */
/**
 * One thing Next up can name (MCO-737): an item to gather, or an open task. Next up walks the plan
 * in its stored order (MCO-736), so a task that comes before the Gathering block is named first.
 */
sealed interface NextUpCard {
    data class Gather(val activity: Activity) : NextUpCard

    /**
     * [isFirst]: the first open task in the plan. [gatherAfter] is today's gathering pick when the
     * Gathering block comes after this task, so the card can say where the work goes next.
     */
    data class TaskCard(val task: ActionTask, val isFirst: Boolean, val gatherAfter: Activity?) : NextUpCard
}

object NextUpPick {

    /** Enough alternatives that "something else" is useful, few enough to render inline. */
    const val CANDIDATES = 5

    /**
     * Ordered candidates, best first. Empty when there is nothing left to do.
     *
     * [progress] is item id -> amount collected, the same map the rows use.
     */
    fun of(plan: GatheringPlan?, progress: Map<String, Int> = emptyMap()): List<Activity> {
        if (plan == null) return emptyList()

        val outstanding = plan.activityList.filter { activity ->
            // A node whose demand is already met is not a move, whatever its status.
            (progress[activity.item.id]?.toLong() ?: 0L) < activity.quantity
        }

        // Only things you can actually go and do. NEEDS_ATTENTION covers both kinds of "this
        // needs you" — an unanswered variant question and a BLOCKED node — and neither is a
        // move: one is a decision, which the questions section owns, and the other has no
        // source at any price. The BLOCKED filter below is kept even though the group check
        // already covers today's data, because "blocked" is a status and could appear under
        // another group without this being revisited.
        val work = outstanding.filter { it.group != ActivityGroup.NEEDS_ATTENTION }

        val biggestFirst = compareByDescending<Activity> { it.quantity }.thenBy { it.item.name }

        // A leaf has no unmet inputs, so it is the work you can start without doing anything
        // else first. Everything else is real but may be waiting on something above it.
        val (leaves, downstream) = work
            .filter { it.status != PlanNodeStatus.BLOCKED }
            .partition { it.status == PlanNodeStatus.RAW_GATHER || it.status == PlanNodeStatus.SUPPLIED }

        return (leaves.sortedWith(biggestFirst) + downstream.sortedWith(biggestFirst)).take(CANDIDATES)
    }

    /**
     * What Next up shows, best first: the first stop of the plan that has something left in it (the
     * first open task, or at the Gathering block today's gathering pick), then the rest for
     * "Something else", open tasks first and in plan order, then the other gathering picks.
     * Tasks count as candidates (MCO-737). Empty when nothing is left.
     *
     * [tasks] are in plan order; [gatheringPosition] and [hasGathering] place the block among them
     * the way the plan panel does.
     */
    fun cards(
        plan: GatheringPlan?,
        progress: Map<String, Int>,
        tasks: List<ActionTask>,
        gatheringPosition: Int,
        hasGathering: Boolean,
    ): List<NextUpCard> {
        val gather = of(plan, progress)
        val items = PlanOrder.of(tasks, gatheringPosition, hasGathering)
        val gatheringAt = items.indexOf(PlanItem.Gathering)

        val taskCards = items.withIndex()
            .filter { (_, item) -> item is PlanItem.Task && !item.task.completed }
            .mapIndexed { n, (index, item) ->
                NextUpCard.TaskCard(
                    task = (item as PlanItem.Task).task,
                    isFirst = n == 0,
                    gatherAfter = gather.firstOrNull().takeIf { gatheringAt > index },
                )
            }
        val gatherCards = gather.map { NextUpCard.Gather(it) }

        // The first stop in the plan that has anything left: the block counts only if it has a pick.
        val firstStop = items.firstOrNull { (it is PlanItem.Task && !it.task.completed) || (it == PlanItem.Gathering && gather.isNotEmpty()) }
        val primary: NextUpCard = when (firstStop) {
            null -> return emptyList()
            PlanItem.Gathering -> gatherCards.first()
            else -> taskCards.first()
        }
        return (listOf(primary) + (taskCards + gatherCards).filter { it != primary }).take(CANDIDATES)
    }

    /**
     * A short reason the pick is the pick, shown under it.
     *
     * A farm-supplied pick says which farm and how long it runs for this line (MCO-604): "go and
     * empty it" read as one trip, when 296,800 Iron Nugget is twelve days of a bartering setup
     * filling up. [farmRuns] are the plan's; without them the old sentence stands.
     */
    fun reasonFor(activity: Activity, isFirst: Boolean, farmRuns: List<FarmRun> = emptyList()): String = when {
        activity.status == PlanNodeStatus.SUPPLIED -> farmReason(activity.item.id, farmRuns)
            ?: "A farm already makes this. Go and empty it."
        activity.status == PlanNodeStatus.RAW_GATHER -> "Nothing has to happen first."
        isFirst -> "The largest thing left."
        else -> "Its ingredients are accounted for."
    }

    /** The sentence under a task: "The first open task. Gathering comes after it, starting with 11 shulker boxes of Sand." */
    fun reasonFor(card: NextUpCard.TaskCard, gatherAfterText: String?): String {
        val lead = if (card.isFirst) "The first open task." else "An open task."
        return if (gatherAfterText == null) lead else "$lead Gathering comes after it, starting with $gatherAfterText."
    }

    private fun farmReason(itemId: String, farmRuns: List<FarmRun>): String? {
        val run = farmRuns.firstOrNull { r -> r.items.any { it.line.itemId == itemId } } ?: return null
        val item = run.items.first { it.line.itemId == itemId }
        val hours = item.hoursLeft
            ?: return "${run.projectName} makes this. Empty it as it fills."
        val time = runningTime(hours).removePrefix("~")
        return "${run.projectName} makes this, about $time of running at ${"%,d".format(Locale.ROOT, item.ratePerHour)}/hr. Empty it as it fills."
    }
}
