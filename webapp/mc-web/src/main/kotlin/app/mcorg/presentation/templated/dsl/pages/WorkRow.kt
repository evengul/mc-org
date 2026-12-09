package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.ItemSize
import app.mcorg.presentation.templated.dsl.styledButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.Quantity
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.presentation.templated.dsl.toText
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.engine.plan.ActivityGroup
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.Activity
import app.mcorg.pipeline.resources.FeedsLabel
import app.mcorg.engine.plan.SupplySource
import kotlinx.html.BUTTON
import app.mcorg.presentation.hxSwap
import kotlinx.html.DIV
import kotlinx.html.stream.createHTML
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.span
import app.mcorg.pipeline.resources.FollowedChests
import app.mcorg.pipeline.resources.MeasuredStock
import app.mcorg.pipeline.resources.ProjectMeasurements
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * A work section's rows, rebuilt around one idea: **the counters belong to the line you are
 * actually working, not to all 634 of them.**
 *
 * The old row gave every line the same weight and the same six steppers — `-1728 -64 -1 +1 +64
 * +1728` on a line needing 3 wool as readily as on one needing 111,005 planks. That control block
 * was most of a row's 64–101px, which is how a project page reached 48,000px. A collapsed row here
 * is 40px and carries no steppers at all; pressing **Log** swaps it for a work strip that has
 * them.
 *
 * Any number of lines can be open at once. The working set is **per-device view state**, held in
 * the DOM rather than the database: it is "what am I doing this session", and a stale *in
 * progress* from three days ago would be noise. It becomes server state when work has an owner.
 *
 * Farm-supplied lines are ordinary lines here. They used to be a separate passive band, on the
 * reasoning that a farm solves the item — but emptying a farm is still a trip that takes time, and
 * the only real difference is where the material comes from. That is a label, not a layout.
 */

/**
 * A stand-in for a line that has finished.
 *
 * `GenerateGatheringPlanStep` drops fully-collected targets before planning, so the moment you
 * log the last item the activity disappears from the plan — and a row swap that looks it up finds
 * nothing. Rendering nothing deletes the row out from under the user, which is what happened the
 * first time a chip was ticked. The caller still knows the item and what it needed, so the line
 * is rebuilt from that and renders as done.
 */
internal fun completedActivity(itemId: String, itemName: String, required: Long): Activity =
    Activity(
        item = Item(id = itemId, name = itemName),
        quantity = required,
        crafts = 1,
        leftover = 0,
        status = PlanNodeStatus.RESOLVED,
        group = ActivityGroup.OTHER,
    )

/** One stepper on the open row: the signed [amount] it logs and the [label] it wears. */
internal data class WorkStep(val amount: Int, val label: String, val spoken: String)

/**
 * The steppers an open row offers (MCO-741): shulker box, stack, item — the units players already
 * count in, sized by the item. A banner stacks to 16, so its box is 27 x 16 = 432 and its stack 16;
 * a stack of 64 gives 1,728 and 64. An item that does not stack, or whose stack size is unknown,
 * gets plain item steps: guessing 64 would log the wrong amount.
 */
internal fun workSteps(stackSize: Int?): List<WorkStep> {
    val item = WorkStep(1, "+1", "Add 1")
    val minusItem = WorkStep(-1, "−1", "Remove 1")
    if (stackSize == null || stackSize <= 1) return listOf(minusItem, item)
    val box = stackSize * 27
    return listOf(
        WorkStep(-box, "−1 sb", "Remove 1 shulker box ($box)"),
        WorkStep(-stackSize, "−1 st", "Remove 1 stack ($stackSize)"),
        minusItem,
        item,
        WorkStep(stackSize, "+1 st", "Add 1 stack ($stackSize)"),
        WorkStep(box, "+1 sb", "Add 1 shulker box ($box)"),
    )
}

/**
 * A Collect line's place in its farm's block (MCO-604).
 *
 * The line a farm's time comes from carries no label of its own: the block heading names it ("set
 * by Iron Nugget, 296,800 at 1,000 / hour"), and a "sets the time" beside the row said the same thing
 * less clearly (decided 2026-11-26, in review).
 *
 * @param modeLabel on a chip in a mode that runs under a minute, which mode makes it: those chips
 *   share one heading, so the chip has to say it.
 */
internal data class FarmLineRole(
    val modeLabel: String? = null,
)

/** What the source chip says on a line inside a farm's Collect block. */
internal const val FARM_LINE_SWITCH_LABEL = "Switch source"

/** How a line stands, derived rather than stored (see the file KDoc on the deferred override). */
internal data class WorkRowState(
    val activity: Activity,
    val have: Long,
    val isFarmScale: Boolean,
    val sourceLabel: String?,
    val feeds: FeedsLabel?,
    /** What the tagged chests hold for this item, when anything is tagged (MCO-539). */
    val measured: MeasuredStock? = null,
    /**
     * Non-null on a storage-tracked project (MCO-540): the count is the chests', so the row draws
     * no control that writes one — no tick, no Log, no steppers — and says where the number is from.
     */
    val followed: FollowedChests? = null,
    /** Non-null inside a farm's Collect block, whose heading names the farm (MCO-604). */
    val farmRole: FarmLineRole? = null,
    /** How far the item stacks; null when unknown, and every count is then plain (MCO-707). */
    val stackSize: Int? = null,
) {
    val need: Long get() = activity.quantity
    val remainingQuantity: Quantity get() = Quantity(remaining, stackSize)
    val needQuantity: Quantity get() = Quantity(need, stackSize)

    /** MCO-707 rule 6: the need appears beside a list row's figure only once something is gathered. */
    val showsNeed: Boolean get() = have > 0

    /** MCO-707 rule 4: stacks that are not 64 say so ("stacks of 16"). */
    val unitNote: String? get() = remainingQuantity.unitNote() ?: needQuantity.unitNote()

    /**
     * Whether the material comes from something that already makes it, rather than from a trip
     * you plan yourself. Changes the *label* on the line and nothing else.
     *
     * It used to suppress the counter as well, on MCO-403's reasoning that "a supplied item
     * terminates its chain, so a collected number would count toward a finish line the planner
     * does not have and would never mark the row complete". The first half is true and the second
     * does not follow: the row already prints a demand — 74,557 Cobblestone, 50,000 Gunpowder —
     * and that *is* the finish line. Hauling fifty thousand gunpowder out of a farm is a dozen
     * trips, and it is exactly the work a counter exists to track. What MCO-403 actually
     * described is the planner having nothing to re-derive as you haul, which was never a reason
     * to stop counting.
     */
    val isSupplied: Boolean get() = activity.status == PlanNodeStatus.SUPPLIED
    val remaining: Long get() = (need - have).coerceAtLeast(0)
    val done: Boolean get() = need > 0 && have >= need
    val percent: Int get() = if (need > 0) ((have * 100) / need).coerceIn(0, 100).toInt() else 0
    val slug: String get() = activity.item.id.replace(":", "-")
    val rowId: String get() = "plan-activity-$slug"
    val encodedItemId: String get() = URLEncoder.encode(activity.item.id, StandardCharsets.UTF_8)

    /**
     * The chip's text. Inside a farm's block the heading names the farm, so the chip says what it
     * does instead of repeating the farm; everywhere else it names the source.
     */
    val methodLabel: String
        get() = when {
            farmRole != null -> FARM_LINE_SWITCH_LABEL
            isSupplied -> supplyPrefixed
            else -> sourceLabel ?: "Manual"
        }

    /** "Farm · Cobble farm" / "Manual · Break block" — where the material comes from. */
    val supplyPrefixed: String
        get() = when (val supply = activity.supply) {
            is SupplySource.Farm -> "Farm · ${supply.label}"
            is SupplySource.LinkedProject -> "Project · ${supply.label}"
            null -> sourceLabel ?: "Manual"
        }
}

/**
 * Builds a row's state from the plan.
 *
 * One builder for three callers — the page's first render, the progress endpoint's row swap, and
 * the Log/Stop swap. They rendered the row three slightly different ways before, which is how the
 * name lost its "(Block)" suffix the moment you pressed a counter.
 */
internal fun workRowStateOf(
    activity: Activity,
    progress: Map<String, Int>,
    nodeIngredients: Map<String, String> = emptyMap(),
    feedsLabels: Map<String, FeedsLabel> = emptyMap(),
    farmScaleIds: Set<String> = emptySet(),
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    /** Required: a default here is a caller that silently draws plain counts (MCO-707). */
    stackSizes: StackSizes,
): WorkRowState {
    val need = activity.quantity
    val have = (progress[activity.item.id] ?: 0).toLong().coerceIn(0, maxOf(need, 0))
    // Method plus its detail: "Smelting · 1 Raw Iron", or a pinned loot table's location.
    val detail = nodeIngredients[activity.item.id] ?: activity.source?.let { lootTableName(it) }
    val sourceLabel = listOfNotNull(activity.source?.let(::sourceMethodLabel), detail)
        .joinToString(" · ")
        .ifEmpty { null }
    return WorkRowState(
        activity = activity,
        have = have,
        isFarmScale = activity.item.id in farmScaleIds,
        sourceLabel = sourceLabel,
        feeds = feedsLabels[activity.item.id],
        measured = measurements[activity.item.id],
        followed = measurements.followed,
        stackSize = stackSizes.of(activity.item.id),
    )
}

/**
 * The 40px scan row: tick, name, how it is sourced, what is left, and one button.
 *
 * Everything here is either an identity or a number you read — the only control is the tick, and
 * `Log`, which asks for the row that *does* have controls. `remaining` is the loud number because
 * it is the one that answers "am I done yet"; `of 27,763` is the quiet context.
 */
internal fun FlowContent.workRowCollapsed(worldId: Int, projectId: Int, state: WorkRowState) {
    div(collapsedClasses(state)) { collapsedBody(worldId, projectId, state) }
}

/**
 * The same row as a standalone fragment, for the endpoints that swap one row rather than render
 * a page. kotlinx.html builds a nested element and a root element through different receivers, so
 * the body is shared and only the root differs.
 */
internal fun workRowCollapsedHtml(worldId: Int, projectId: Int, state: WorkRowState): String =
    createHTML().div(collapsedClasses(state)) { collapsedBody(worldId, projectId, state) }

private fun collapsedClasses(state: WorkRowState) =
    "work-row${if (state.done) " work-row--done" else ""}"

private fun DIV.collapsedBody(worldId: Int, projectId: Int, state: WorkRowState) {
    run {
        id = state.rowId
        attributes["data-item-name"] = state.activity.item.name

        workTickBox(worldId, projectId, state)

        // Farm-scale is an attribute of the line, so it is written after the name as muted text
        // (MCO-608): the pill it replaced was louder than the number the row exists to show.
        itemName(
            state.activity.item.id,
            state.activity.item.name,
            nameClasses = "work-row__item",
            flags = if (state.isFarmScale) listOf(FARM_SCALE_FLAG) else emptyList(),
            classes = "work-row__name",
        )

        // Demoted to a ghost chip: which method is a fact you check, not one you act on every row.
        // Inside a farm's block the heading already names the farm, so the chip does not repeat it
        // but says what pressing it does: a bare arrow read as an empty pill (MCO-753).
        ghostButton(small = true, classes = "work-row__source") {
            type = ButtonType.button
            attributes["title"] = "Switch how this is sourced"
            attributes["hx-get"] = "/worlds/$worldId/projects/$projectId/plan/chain/${state.encodedItemId}"
            attributes["hx-target"] = "#project-content"
            attributes["hx-swap"] = "outerHTML"
            attributes["hx-push-url"] = "/worlds/$worldId/projects/$projectId?drill=${state.encodedItemId}"
            attributes["data-drill-nav"] = "in"
            span("work-row__swap") { +"⇆" }
            span("work-row__method") { +state.methodLabel }
        }

        span("work-row__remaining") {
            // How much to fill, rounded up to its largest unit: 296,800 nuggets is "172 sb" (MCO-707).
            quantity(state.remainingQuantity.rounded(), classes = "work-row__left")
            // The need only once something is gathered, and then with "left": the number counts
            // down, and a done line's bare "0 of 2 sb" would read as nothing gathered.
            // The need is drawn by quantity() too, so its unit is muted like the figure's ("left of 2 sb").
            if (state.showsNeed || state.unitNote != null) {
                span("work-row__of") {
                    if (state.showsNeed) {
                        +"left of "
                        quantity(state.needQuantity.rounded())
                    }
                    state.unitNote?.let { +(if (state.showsNeed) " · $it" else it) }
                }
            }
        }

        workRowDrift(worldId, projectId, state)

        // No Log on a followed row: Log opens the strip, and the strip is counters. The action is
        // the row's last column, so leaving it out moves nothing else along.
        if (state.followed == null) {
            workRowAction(worldId, projectId, state, working = false)
        }
    }
}

/**
 * The expanded strip: the same line, with the controls it needs while you are on it.
 *
 * Swapped in by `Log` rather than rendered hidden on every row — 634 hidden strips is the wall
 * this whole change exists to remove.
 */
internal fun FlowContent.workRowStrip(worldId: Int, projectId: Int, state: WorkRowState) {
    div("work-row work-row--working") { stripBody(worldId, projectId, state) }
}

/** The strip as a standalone fragment — see [workRowCollapsedHtml] on why this exists. */
internal fun workRowStripHtml(worldId: Int, projectId: Int, state: WorkRowState): String =
    createHTML().div("work-row work-row--working") { stripBody(worldId, projectId, state) }

private fun DIV.stripBody(worldId: Int, projectId: Int, state: WorkRowState) {
    run {
        id = state.rowId
        attributes["data-item-name"] = state.activity.item.name

        div("work-strip") {
            div("work-strip__head") {
                div("work-strip__identity") {
                    div("work-strip__title") {
                        itemName(state.activity.item.id, state.activity.item.name, nameClasses = "work-strip__name")
                        // Labelled, never colour alone — the primary user is red-green colour-blind.
                        span("badge badge--in-progress") { +"In progress" }
                    }
                    secondaryButton(small = true, classes = "work-strip__source") {
                        type = ButtonType.button
                        attributes["title"] = "Switch how this is sourced"
                        attributes["hx-get"] =
                            "/worlds/$worldId/projects/$projectId/plan/chain/${state.encodedItemId}"
                        attributes["hx-target"] = "#project-content"
                        attributes["hx-swap"] = "outerHTML"
                        attributes["hx-push-url"] =
                            "/worlds/$worldId/projects/$projectId?drill=${state.encodedItemId}"
                        attributes["data-drill-nav"] = "in"
                        span("work-row__swap") { +"⇆" }
                        +state.supplyPrefixed
                    }
                }
                div("work-strip__figure") {
                    // Exact where you log (MCO-707 rule 2): the full breakdown, then the plain count.
                    quantity(state.remainingQuantity.exact(), classes = "work-strip__remaining", suffix = "left")
                    span("work-strip__unit") {
                        // "left of", as the row says it: a done line's "0 of 2,281" reads as nothing gathered.
                        +if (state.have > 0) "${formatPlainCount(state.remaining)} left of ${formatPlainCount(state.need)} items"
                        else "${formatPlainCount(state.need)} items · nothing gathered yet"
                    }
                }
            }

            div("progress work-strip__progress") {
                div("progress__fill") {
                    attributes["style"] = "width: ${state.percent}%"
                    attributes["role"] = "progressbar"
                    attributes["aria-valuenow"] = state.have.toString()
                    attributes["aria-valuemin"] = "0"
                    attributes["aria-valuemax"] = state.need.toString()
                }
            }

            div("work-strip__actions") {
                div("work-strip__logged") {
                    label("work-strip__logged-label") {
                        attributes["for"] = "logged-${state.slug}"
                        +"Logged"
                    }
                    input(classes = "work-strip__logged-input") {
                        type = InputType.text
                        id = "logged-${state.slug}"
                        attributes["inputmode"] = "numeric"
                        attributes["value"] = state.have.toString()
                        attributes["aria-label"] =
                            "Logged amount of ${state.activity.item.name}, ${state.need} needed"
                        attributes["data-item-id"] = state.activity.item.id
                        attributes["data-required"] = state.need.toString()
                        attributes["data-have"] = state.have.toString()
                        attributes["data-post"] = progressUrl(worldId, projectId)
                        attributes["data-row"] = state.rowId
                    }
                    span("work-strip__need") { +"/ ${formatPlainCount(state.need)}" }

                    span("work-strip__divider")

                    span("work-strip__steps") {
                        workSteps(state.stackSize).forEach { step ->
                            val minus = if (step.amount < 0) " work-strip__step--minus" else ""
                            secondaryButton(small = true, classes = "work-strip__step$minus") {
                                type = ButtonType.button
                                attributes["aria-label"] = step.spoken
                                stepAttributes(worldId, projectId, state, step.amount)
                                +step.label
                            }
                        }
                    }
                }

                div("work-strip__done") {
                    // Not on a line that is already done (opened again with Reopen): there is
                    // nothing left to log, and the steppers are how a done line comes down.
                    if (!state.done) primaryButton(small = true) {
                        type = ButtonType.button
                        // Marking done is "log the rest": with no stored override, done is
                        // have >= need, so completing the count *is* completing the line.
                        markDoneAttributes(worldId, projectId, state, working = true)
                        +"Mark line done"
                    }
                    ghostButton(small = true) {
                        type = ButtonType.button
                        workRowSwapAttributes(worldId, projectId, state, working = false)
                        +"Close"
                    }
                }
            }

            state.feeds?.let { feeds ->
                span("work-strip__feeds") {
                    feeds.title?.let { attributes["title"] = it }
                    +feeds.text
                }
            }

            // MCO-249: report the line's source as wrong, without leaving the strip.
            div("work-strip__report") {
                val slotId = "source-report-" + state.activity.item.id.replace(Regex("[^a-zA-Z0-9]"), "-")
                // The line's own item as the step: a line that is not a target is drawn inside the
                // chain of the first target that uses it, whose root would be a different item.
                sourceReportTrigger(worldId, projectId, state.encodedItemId, slotId, encodedNodeId = state.encodedItemId)
                sourceReportSlot(slotId)
            }
        }
    }
}

/** Log / Logging / Reopen — one button whose label says which of the three states you are in. */
private fun FlowContent.workRowAction(
    worldId: Int,
    projectId: Int,
    state: WorkRowState,
    working: Boolean,
) {
    val variant = when {
        state.done -> ButtonVariant.GHOST
        working -> ButtonVariant.PRIMARY
        else -> ButtonVariant.SECONDARY
    }
    styledButton(variant, small = true, classes = "work-row__action") {
        type = ButtonType.button
        if (state.done) {
            // Reopening means logging less than you need; the count field in the strip is where
            // you say how much. Until a stored done-override exists, this opens the strip rather
            // than guessing a number.
            workRowSwapAttributes(worldId, projectId, state, working = true)
            +"Reopen"
        } else {
            workRowSwapAttributes(worldId, projectId, state, working = true)
            +"Log"
        }
    }
}

/**
 * The tick box. Marks the line done by logging what is left, and says so in its title rather
 * than only in colour.
 */
private fun FlowContent.workTickBox(worldId: Int, projectId: Int, state: WorkRowState) {
    button(classes = "work-row__tick${if (state.done) " work-row__tick--done" else ""}") {
        type = ButtonType.button
        attributes["aria-pressed"] = state.done.toString()
        attributes["aria-label"] =
            if (state.done) "${state.activity.item.name} is done" else "Mark ${state.activity.item.name} done"
        if (state.followed != null) {
            // Still drawn, because done-ness is worth reading down the column; just not pressable.
            disabled = true
            attributes["title"] = FOLLOWED_TITLE
            if (!state.done) attributes["aria-label"] = "${state.activity.item.name}, counted from chests"
        } else {
            attributes["title"] = if (state.done) "Done. Untick to start it over" else "Mark done"
            markDoneAttributes(worldId, projectId, state, working = false, toggle = true)
        }
        if (state.done) +"✓"
    }
}

private fun progressUrl(worldId: Int, projectId: Int) =
    "/worlds/$worldId/projects/$projectId/plan/progress"

/** Steppers post a delta against the same endpoint the old row used. */
private fun kotlinx.html.CommonAttributeGroupFacade.stepAttributes(
    worldId: Int,
    projectId: Int,
    state: WorkRowState,
    amount: Int,
) {
    attributes["hx-patch"] = progressUrl(worldId, projectId)
    attributes["hx-vals"] =
        """{"itemId": "${state.activity.item.id}", "amount": $amount, "required": ${state.need}, "working": true}"""
    attributes["hx-target"] = "#${state.rowId}"
    attributes["hx-swap"] = "outerHTML"
}

/**
 * "Log the rest of it": the delta that takes have to need. With [toggle] (the tick box) a done
 * line goes back to nothing instead, as the small-job chip does. A done line has nothing left,
 * and the endpoint refuses a zero delta.
 */
private fun kotlinx.html.CommonAttributeGroupFacade.markDoneAttributes(
    worldId: Int,
    projectId: Int,
    state: WorkRowState,
    working: Boolean,
    toggle: Boolean = false,
) {
    val amount = if (toggle && state.done) -state.need else state.remaining
    attributes["hx-patch"] = progressUrl(worldId, projectId)
    attributes["hx-vals"] =
        """{"itemId": "${state.activity.item.id}", "amount": $amount, "required": ${state.need}, "working": $working}"""
    attributes["hx-target"] = "#${state.rowId}"
    attributes["hx-swap"] = "outerHTML"
}

/** Asks the server for this row in the other form. The working set lives in the DOM. */
private fun kotlinx.html.CommonAttributeGroupFacade.workRowSwapAttributes(
    worldId: Int,
    projectId: Int,
    state: WorkRowState,
    working: Boolean,
) {
    attributes["hx-get"] =
        "/worlds/$worldId/projects/$projectId/plan/row/${state.encodedItemId}?working=$working"
    attributes["hx-target"] = "#${state.rowId}"
    attributes["hx-swap"] = "outerHTML"
}

/** A line over the world's farm-scale threshold: more than is worth gathering by hand. */
internal const val FARM_SCALE_FLAG = "farm-scale"

/**
 * Splits "Oak Log (Block)" into its name and its kind.
 *
 * The suffix is part of the stored name — `ExtractionContext` appends " (Block)" / " (Item)"
 * when it builds the catalog, because `Redstone` is otherwise two different things. The design
 * sets the kind in its own quieter type, so it has to come apart again here. Anything without a
 * trailing parenthetical is left whole rather than guessed at.
 */
internal fun splitKind(name: String): Pair<String, String> {
    if (!name.endsWith(")")) return name to ""
    val open = name.lastIndexOf(" (")
    if (open <= 0) return name to ""
    return name.substring(0, open) to name.substring(open + 1)
}

/**
 * The box chips sit in. Every [smallJobChip] goes in one, because the chip's swap lives here.
 *
 * A chip replaces itself, and a 554-material plan draws 579 of them, so each saying
 * `hx-target="#<its own id>" hx-swap="outerHTML"` was 44 KB of the page (MCO-655). The chip
 * now names no target, which in htmx is the element that sent the request, and this box carries
 * `hx-swap` once for every chip inside it, nested boxes included.
 *
 * Measured in htmx 4 with `implicitInheritance`, and the reason this box carries no `hx-target`:
 * an `hx-target` on any ancestor is inherited by every chip below it, and an inherited
 * `hx-target="this"` names that ancestor rather than the chip. Either way one tick would replace
 * the whole box. `SmallJobChipTargetTest` walks a whole page for such an ancestor.
 */
internal fun FlowContent.smallJobChips(classes: String = "small-jobs__chips", block: DIV.() -> Unit) {
    div(classes) {
        hxSwap("outerHTML")
        block()
    }
}

/** One chip: tick, name, what is left. Ticking logs the remainder, which is what done means. */
internal fun FlowContent.smallJobChip(worldId: Int, projectId: Int, state: WorkRowState) {
    button(classes = chipClasses(state)) { chipBody(worldId, projectId, state) }
}

/** The chip as a standalone fragment — see [workRowCollapsedHtml] on why this exists. */
internal fun smallJobChipHtml(worldId: Int, projectId: Int, state: WorkRowState): String =
    createHTML().button(classes = chipClasses(state)) { chipBody(worldId, projectId, state) }

private fun chipClasses(state: WorkRowState) =
    "small-job${if (state.done) " small-job--done" else ""}"

private fun BUTTON.chipBody(worldId: Int, projectId: Int, state: WorkRowState) {
    run {
        type = ButtonType.button
        id = state.rowId
        attributes["aria-pressed"] = state.done.toString()
        if (state.followed != null) {
            // A chip is a tick with a name; on a followed project the tick writes nothing (MCO-540).
            disabled = true
            attributes["title"] = FOLLOWED_TITLE
            attributes["aria-label"] =
                if (state.done) "${state.activity.item.name} is done"
                else "${state.activity.item.name}, ${state.remaining} left, counted from chests"
        } else {
            attributes["aria-label"] =
                if (state.done) "${state.activity.item.name} is done"
                else "Mark ${state.activity.item.name} done, ${state.remaining} left"
            attributes["hx-patch"] = "/worlds/$worldId/projects/$projectId/plan/progress"
            attributes["hx-vals"] =
                """{"itemId": "${state.activity.item.id}", "amount": ${if (state.done) -state.need else state.remaining}, "required": ${state.need}, "chip": true}"""
            // No hx-target or hx-swap: the chip replaces itself, as its box says (smallJobChips).
        }

        span("small-job__tick") { if (state.done) +"✓" }
        // The count follows the name on its line, so it goes in the item's trailing slot (MCO-519).
        itemName(state.activity.item.id, state.activity.item.name, ItemSize.CHIP, nameClasses = "small-job__name") {
            span("small-job__count") { quantity(state.remainingQuantity.rounded()) }
        }
        state.farmRole?.modeLabel?.let { span("small-job__mode") { +it } }
    }
}

/**
 * What the tagged chests hold for this line (MCO-539).
 *
 * This is the view people actually work from, so the measurement has to be here and not only on
 * the plan table — a number on a tab nobody opens is the same as no number.
 *
 * Adopting posts to the row's own progress endpoint with `adopt=true` rather than a delta. The
 * delta path stamps `progress_source = 'manual'`, which would claim a human typed what the sweep
 * measured; and a plan item may have no `resource_gathering` row at all, so the row-id adopt the
 * plan table uses cannot address it.
 */
private fun DIV.workRowDrift(worldId: Int, projectId: Int, state: WorkRowState) {
    // ⚠ Exactly one child, always — the row is a grid with a declared column count, so an element
    // that appears on some rows and not others pushes everything after it into the next column and
    // then out of the row entirely. That is what a conditional pair of children did here: the rows
    // with a measurement grew wider than the rest and the grid overflowed its container.
    span("work-row__chests") {
        state.followed?.let { followed ->
            followedLabel(state.measured, followed)
            return@span
        }
        val measured = state.measured ?: return@span
        if (measured.containerCount == 0) return@span
        val delta = measured.measured - state.have
        if (delta == 0L) return@span

        // One element, not two. A "chests 9" label beside a "Set to 9" button says nine twice and
        // explains neither; the button carries the number, and where it comes from is said once at
        // the top of the page rather than on every row that has no width for it.
        ghostButton(small = true, classes = "work-row__adopt") {
            type = ButtonType.button
            attributes["hx-patch"] = "/worlds/$worldId/projects/$projectId/plan/progress"
            attributes["hx-vals"] =
                """{"itemId": "${state.activity.item.id}", "amount": 0, "required": ${state.need}, "adopt": true, "working": false}"""
            attributes["hx-target"] = "#${state.rowId}"
            attributes["hx-swap"] = "outerHTML"
            attributes["title"] =
                "In ${measured.containerCount} tagged container(s). This counts them as gathered."
            attributes["aria-label"] =
                "Set ${state.activity.item.name} to ${measured.measured}, what the tagged chests hold"
            +("Sync with mod: " + formatPlainCount(measured.measured))
        }
    }
}
