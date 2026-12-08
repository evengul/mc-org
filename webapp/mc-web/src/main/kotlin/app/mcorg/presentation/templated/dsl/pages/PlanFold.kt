package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.engine.plan.Activity
import app.mcorg.engine.plan.ActivityGroup
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.resources.FarmRun

/**
 * One "N more" fold of small-job chips on the plan, by a name that survives a page load.
 *
 * The page draws a fold shut and empty, and its chips are fetched the first time it opens
 * (MCO-819): on a 554-material plan the folds were 362 KB of a 562 KB page that most players never
 * open. The route that answers the fetch finds the fold again by this key and works its chips out
 * with [foldedChipStates], which is what the page itself folds by, so the two cannot disagree about
 * which chips a fold holds.
 */
internal sealed interface PlanFold {
    val key: String

    /** The strip at the foot of a work section: the chips after the first [SMALL_JOB_CHIPS]. */
    data class Strip(val group: ActivityGroup) : PlanFold {
        override val key: String get() = "strip-${group.name.lowercase()}"
    }

    /**
     * "Show all" in one of a farm's Collect lines, after the first [BLOCK_CHIPS] chips. [mode] is
     * the index into the run's modes, or null for a farm without modes, whose lines are one run.
     */
    data class Collect(val farmId: Int, val mode: Int?) : PlanFold {
        override val key: String get() = "farm-$farmId-${mode ?: "all"}"
    }

    /** The `details` element's id, which the placeholder inside it listens to. */
    val detailsId: String get() = "fold-$key"

    fun url(worldId: Int, projectId: Int) = "/worlds/$worldId/projects/$projectId/plan/fold/$key"

    companion object {
        private val farmKey = Regex("""farm-(\d+)-(all|\d+)""")

        fun parse(key: String): PlanFold? {
            if (key.startsWith("strip-")) {
                val group = ActivityGroup.entries.firstOrNull { it.name.lowercase() == key.removePrefix("strip-") }
                return group?.let(::Strip)
            }
            val match = farmKey.matchEntire(key) ?: return null
            val (farm, mode) = match.destructured
            return Collect(farm.toIntOrNull() ?: return null, if (mode == "all") null else mode.toIntOrNull() ?: return null)
        }
    }
}

/** How many chips a section's strip shows before "N more". */
internal const val SMALL_JOB_CHIPS = 24

/**
 * Chips a Collect line shows before "Show all". An End Trading Hall makes forty kinds of glazed
 * terracotta, one each; a wall of them under one heading buries the next farm.
 */
internal const val BLOCK_CHIPS = 8

/** A section's lines in the order it draws them. */
internal fun sectionOrder(group: ActivityGroup, activities: List<Activity>): List<Activity> =
    // Independent groups (raw activities with no intra-group ingredient edges) sort
    // biggest-pile-first so gathering is prioritised by quantity. Smelt/Craft keep the
    // engine's topological order so an ingredient still precedes what it builds.
    if (group in QUANTITY_SORTED_GROUPS) {
        activities.sortedWith(compareByDescending<Activity> { it.quantity }.thenBy { it.item.name })
    } else {
        activities
    }

/**
 * Groups whose rows carry no ingredient edges between each other, so they can be sorted
 * by quantity for prioritisation without breaking the "ingredients before consumers" reading
 * that Smelt/Craft rely on.
 */
private val QUANTITY_SORTED_GROUPS = setOf(
    ActivityGroup.COLLECT_SUPPLIED,
    ActivityGroup.GATHER,
    ActivityGroup.HUNT,
    ActivityGroup.LOOT,
    ActivityGroup.TRADE,
)

/** The Collect lines no farm block draws, which go to an ordinary work section below them. */
internal fun uncoveredLines(activities: List<Activity>, runs: List<FarmRun>): List<Activity> {
    val covered = runs.flatMapTo(mutableSetOf()) { run -> run.items.map { it.line.itemId } }
    return activities.filterNot { it.item.id in covered }
}

/**
 * The chips [fold] holds, drawn as the page would have drawn them; null when the plan has no such
 * fold (anymore). [stateOf] must be the page's own: the same progress, chest counts and farm-scale
 * badges.
 */
internal fun foldedChipStates(
    fold: PlanFold,
    plan: GatheringPlan,
    farmRuns: List<FarmRun>,
    stateOf: (Activity) -> WorkRowState,
): List<WorkRowState>? {
    val planTotal = plan.activityList.sumOf { it.quantity }
    fun ordered(group: ActivityGroup) = sectionOrder(group, plan.activityList.filter { it.group == group })

    return when (fold) {
        is PlanFold.Strip -> {
            if (fold.group == ActivityGroup.NEEDS_ATTENTION) return null
            val ordered = ordered(fold.group)
            val lines = if (fold.group == ActivityGroup.COLLECT_SUPPLIED && farmRuns.isNotEmpty()) {
                uncoveredLines(ordered, farmRuns)
            } else {
                ordered
            }
            ActivitySectionLayout.of(lines, planTotal).folded.drop(SMALL_JOB_CHIPS).map(stateOf)
        }
        is PlanFold.Collect -> {
            val run = farmRuns.firstOrNull { it.projectId == fold.farmId } ?: return null
            val ordered = ordered(ActivityGroup.COLLECT_SUPPLIED)
            val leadIds = ActivitySectionLayout.of(ordered, planTotal).lead.mapTo(mutableSetOf()) { it.item.id }
            val state = run.stateOf(ordered.associateBy { it.item.id }, stateOf)
            val (items, mode) = when (fold.mode) {
                null -> {
                    if (run.farmModeCount != 0) return null
                    run.modes.flatMap { it.items } to run.modes.singleOrNull()
                }
                else -> {
                    if (run.farmModeCount == 0) return null
                    val mode = run.modes.getOrNull(fold.mode)?.takeUnless { it.isToken } ?: return null
                    mode.items to mode
                }
            }
            modeSplit(items, mode, leadIds, state).chips.drop(BLOCK_CHIPS)
        }
    }
}
