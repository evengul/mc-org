package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.ItemSize
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.emptyState
import app.mcorg.presentation.templated.dsl.modal
import app.mcorg.presentation.templated.dsl.modalActions
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.toText
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.domain.idea.canBeOpenedBy
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectProduction
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.pipeline.project.ProjectReadiness
import app.mcorg.pipeline.task.PlanItem
import app.mcorg.pipeline.task.PlanOrder
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.templated.dsl.taskRowItem
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.domain.model.world.World
import app.mcorg.engine.model.ItemSourceGraph
import app.mcorg.engine.plan.Activity
import app.mcorg.engine.plan.ActivityGroup
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.engine.plan.TagAssumption
import app.mcorg.engine.plan.PlanNodeStatus
import app.mcorg.engine.plan.PlanOverrides
import app.mcorg.engine.plan.SupplySource
import app.mcorg.pipeline.resources.FarmDismissal
import app.mcorg.pipeline.resources.FarmRun
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.pipeline.resources.FarmScaleDemand
import app.mcorg.pipeline.resources.FarmScaleDemands
import app.mcorg.pipeline.project.SELECTED_DESIGN_FIELD
import app.mcorg.pipeline.resources.FarmSuggestion
import app.mcorg.pipeline.resources.FarmSuggestionChoice
import app.mcorg.pipeline.resources.FarmSuggestionChoices
import app.mcorg.pipeline.resources.RecommendationReason
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.presentation.hxDelete
import app.mcorg.presentation.loadOnArrival
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxIndicator
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.pipeline.resources.MeasuredStock
import app.mcorg.pipeline.resources.ProjectMeasurements
import app.mcorg.presentation.templated.dsl.TabItem
import app.mcorg.presentation.templated.dsl.addTaskInline
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.progressBar
import app.mcorg.presentation.templated.dsl.projectLocationField
import app.mcorg.presentation.templated.dsl.projectNameField
import app.mcorg.presentation.templated.dsl.projectStateField
import app.mcorg.presentation.templated.dsl.tabStrip
import java.util.Locale
import kotlinx.html.summary
import kotlinx.html.details
import kotlinx.html.*
import kotlinx.html.stream.createHTML
import app.mcorg.engine.plan.TargetTree
import app.mcorg.pipeline.resources.FeedsLabel
import app.mcorg.pipeline.resources.buildFeedsLabels
import app.mcorg.pipeline.resources.PendingFarmItem
import app.mcorg.pipeline.resources.PendingFarmSupply
import app.mcorg.pipeline.resources.PlannedFarmAnswer
import app.mcorg.pipeline.resources.PlannedFarmAnswers
import app.mcorg.pipeline.resources.answeredIds
import app.mcorg.pipeline.resources.buildNodeIngredients
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

fun projectDetailPage(
    user: TokenProfile,
    project: Project,
    worldName: String,
    resources: List<ResourceGatheringItem>,
    tasks: List<ActionTask>,
    isWorldAdmin: Boolean = false,
    plan: GatheringPlan? = null,
    progressMap: Map<String, Int> = emptyMap(),
    /** What tagged chests hold, by item id (MCO-539). Empty where nothing is tagged. */
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    productions: ProductionsView = ProductionsView(emptyList()),
    pendingFarms: List<PendingFarmSupply> = emptyList(),
    drillTarget: TargetTree? = null,
    drillCandidateCounts: Map<String, Int> = emptyMap(),
    drillNodeIngredients: Map<String, String> = emptyMap(),
    drillHighlightItemId: String? = null,
    drillOverrides: PlanOverrides = PlanOverrides.NONE,
    drillGraph: ItemSourceGraph? = null,
    farmScaleThreshold: Int = World.DEFAULT_FARM_SCALE_THRESHOLD,
    farmSuggestions: List<FarmSuggestion> = emptyList(),
    /** Stored ids this world's Minecraft version has no catalog entry for (MCO-157). */
    versionGaps: Set<String> = emptySet(),
    /** Farm-scale demand this world has decided against (MCO-407). */
    farmDismissals: List<FarmDismissal> = emptyList(),
    /** How long each farm runs for this plan (MCO-604); empty draws Collect as one panel, as before. */
    farmRuns: List<FarmRun> = emptyList(),
    /** On a running farm's page, what the world's plans ask of it (MCO-605); null elsewhere. */
    farmAsks: FarmAsks? = null,
    /** Whether a farm can make an item in this world's version (MCO-565). Required: a default here is how a caller would bring tuff back. */
    isRenewable: (String) -> Boolean,
    /** How far each item stacks, for counts in boxes (MCO-707). Required, like [isRenewable]. */
    stackSizes: StackSizes,
): String = pageShell(
    pageTitle = project.name,
    user = user,
) {
    appHeader(
        // Without this the mobile header falls back to "Seam" — and since MCO-474 made that
        // name the only way back out of a project on a phone, it was a link labelled with the
        // product name that went to a world.
        worldName = worldName,
        worldId = project.worldId,
        user = user,
        isWorldAdmin = isWorldAdmin,
        // The page's second phone bar is gone (MCO-718): the back arrow lives in the header and
        // Project settings in the drawer.
        back = HeaderBack(Link.Worlds.world(project.worldId).roadmap().to, "Roadmap"),
        projectSettingsHref = Link.Worlds.world(project.worldId).project(project.id).settings().to,
        breadcrumbBlock = {
            link("Worlds", "/worlds")
                .link(worldName, Link.Worlds.world(project.worldId).roadmap().to)
                .current(project.name)
        }
    )
    main {
        container {
            // Desktop header
            div("project-detail__header") {
                div("project-detail__header-left") {
                    projectNameField(project)
                    div("project-detail__meta") {
                        projectStateField(project)
                        projectLocationField(project)
                        projectProductionsField(project, productions)
                        projectImportedFromIdea(project, user)
                    }
                    gatheringOverallProgress(project.id, project.worldId, resources, plan, progressMap)
                }
                div("project-detail__header-right") {
                    projectSettingsLink(project)
                }
            }

            farmAsks?.let { farmSetItTo(project.worldId, worldName, it) }

            div {
                id = "project-content"
                if (drillTarget != null) {
                    // ?drill=<item> deep-links straight into a target's chain (reload/share-safe).
                    drillChainContent(
                        project, drillTarget, drillCandidateCounts, drillNodeIngredients,
                        overrides = drillOverrides, graph = drillGraph, highlightItemId = drillHighlightItemId,
                        assumptions = plan?.assumptions.orEmpty(), stackSizes = stackSizes,
                    )
                } else {
                    gatheringPlannerContent(project, resources, tasks, plan, progressMap, measurements, pendingFarms, farmScaleThreshold, farmSuggestions, versionGaps, isWorldAdmin, farmDismissals, farmRuns, isRenewable, stackSizes)
                }
            }
        }
    }
    dialog {
        id = "resource-panel"
        div {
            id = "resource-panel-content"
        }
    }
}

/**
 * Where the project came from, when it was imported from an idea (MCO-61). Drawn only when the idea
 * route would open the idea for this viewer: the rest of the world gets no link and no name, since
 * a private idea's route answers them with 404 and its name is not theirs to see, and nobody gets a
 * link to an idea reverted to a draft for editing.
 */
private fun FlowContent.projectImportedFromIdea(project: Project, user: TokenProfile) {
    val idea = project.importedFromIdea ?: return
    if (!idea.canBeOpenedBy(user)) return
    span("project-detail__idea") {
        +"Imported from "
        a(href = Link.Ideas.single(idea.id), classes = "project-detail__idea-link") { +idea.name }
    }
}

/**
 * The way into the project's settings (MCO-540) — labelled, and in the header beside the name
 * rather than a bare gear at the far edge of the app bar. The delete that used to sit here is on
 * the settings page now, one deliberate step further from a stray click.
 */
private fun FlowContent.projectSettingsLink(project: Project) {
    linkButton(ButtonVariant.SECONDARY, small = true, classes = "project-detail__settings") {
        href = Link.Worlds.world(project.worldId).project(project.id).settings().to
        span { attributes["aria-hidden"] = "true"; +"⚙ " }
        +"Settings"
    }
}

/**
 * Overall gathering progress bar shown in the page header.
 * When a plan is available, totals come from countable activities (RESOLVED/RAW_GATHER).
 * Collected values come from [progressMap] (all persisted progress for the project),
 * which covers both defined targets and engine-derived activities.
 */
private fun FlowContent.gatheringOverallProgress(
    projectId: Int,
    worldId: Int,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int> = emptyMap(),
    /** What tagged chests hold, by item id (MCO-539). Empty where nothing is tagged. */
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
) {
    val (totalRequired, totalCollected) = overallProgressTotals(resources, plan, progressMap)

    if (totalRequired > 0) {
        div("project-detail__overall-progress") {
            // Label lives INSIDE #overall-progress so the OOB swap after a counter update
            // refreshes both the label and the bar together (it previously left a stale label).
            div {
                id = "overall-progress"
                overallProgressInner(totalRequired, totalCollected)
            }
        }
    }
}

/** (totalRequired, totalCollected) for the header: from the plan when there is one, else the targets. */
private fun overallProgressTotals(
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int>,
): Pair<Long, Long> = if (plan != null) {
    planProgressTotals(plan, progressMap)
} else {
    val filtered = resources.filter { it.required > 0 }
    filtered.sumOf { it.required }.toLong() to filtered.sumOf { it.collected }.toLong()
}

/**
 * Out-of-band refresh of the header's #overall-progress, for a response that re-renders
 * `#project-content`: the header sits outside it, and a change to the plan changes its totals.
 * Totalled exactly as [gatheringOverallProgress] totals the page.
 */
fun overallProgressOobFragment(
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int>,
): String = createHTML().div {
    id = "overall-progress"
    hxOutOfBands("outerHTML:#overall-progress")
    val (totalRequired, totalCollected) = overallProgressTotals(resources, plan, progressMap)
    if (totalRequired > 0) overallProgressInner(totalRequired, totalCollected)
}

/** Inner content of #overall-progress: the "N% gathered · M to go" label + the bar. */
fun FlowContent.overallProgressInner(totalRequired: Long, totalCollected: Long) {
    val pct = if (totalRequired > 0) (totalCollected * 100 / totalRequired) else 0
    val toGo = (totalRequired - totalCollected).coerceAtLeast(0)
    p("project-detail__overall-progress-label") {
        +"$pct% gathered · ${formatPlainCount(toGo)} to go"
    }
    progressBar(totalCollected.toInt().coerceAtMost(totalRequired.toInt()), totalRequired.toInt())
}

/**
 * Computes (totalRequired, totalCollected) from countable plan activities.
 * Only RESOLVED and RAW_GATHER activities contribute to the progress counter.
 * Collected is sourced from [progressMap] (resource_gathering_progress for the whole project),
 * so derived activities that have persisted progress are counted correctly.
 */
internal fun planProgressTotals(plan: GatheringPlan, progressMap: Map<String, Int>): Pair<Long, Long> {
    // SUPPLIED counts: emptying a farm is work with a quantity, and leaving it out meant the
    // header read 0% while you hauled 74,557 cobblestone. OPEN_TAG and BLOCKED still do not —
    // their quantities are provisional until the question is answered.
    val countable = plan.activityList.filter {
        it.status == PlanNodeStatus.RESOLVED ||
            it.status == PlanNodeStatus.RAW_GATHER ||
            it.status == PlanNodeStatus.SUPPLIED
    }
    val totalRequired = countable.sumOf { it.quantity }
    val totalCollected = countable.sumOf { activity ->
        (progressMap[activity.item.id] ?: 0).toLong()
    }
    return totalRequired to totalCollected
}

/**
 * The gathering planner.
 *
 * The lens pills (List / Next up / Sessions) are gone (MCO-481). Two of the three were stubs
 * rendering "coming soon", so the strip was a whole level of navigation carrying one real
 * destination. Next up is a widget below instead — the answer is worth having *while* you work,
 * not somewhere you have to go. Sessions stays unbuilt: MCO-224 specs it as geography trips and
 * MCO-225 says that data does not exist yet, so it would render its own fallback.
 */
fun FlowContent.gatheringPlannerContent(
    project: Project,
    resources: List<ResourceGatheringItem>,
    tasks: List<ActionTask>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int> = emptyMap(),
    /** What tagged chests hold, by item id (MCO-539). Empty where nothing is tagged. */
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    pendingFarms: List<PendingFarmSupply> = emptyList(),
    farmScaleThreshold: Int = World.DEFAULT_FARM_SCALE_THRESHOLD,
    farmSuggestions: List<FarmSuggestion> = emptyList(),
    /** Stored ids this world's Minecraft version has no catalog entry for (MCO-157). */
    versionGaps: Set<String> = emptySet(),
    isWorldAdmin: Boolean = false,
    /** Farm-scale demand this world has decided against (MCO-407). */
    farmDismissals: List<FarmDismissal> = emptyList(),
    /** How long each farm runs for this plan (MCO-604); empty draws Collect as one panel, as before. */
    farmRuns: List<FarmRun> = emptyList(),
    /** Whether a farm can make an item in this world's version (MCO-565). Required: a default here is how a caller would bring tuff back. */
    isRenewable: (String) -> Boolean,
    stackSizes: StackSizes,
    /** Arrange mode of the PLAN panel (MCO-736). */
    arrange: Boolean = false,
) {
    // Next up only speaks once the questions are answered (MCO-504).
    //
    // Even's framing: "what's next is mostly relevant AFTER the questions have been answered.
    // When those questions are there, they are the most important thing, and now they're asked
    // in two different places." Both halves matter. The duplication was the visible problem —
    // the same variant question rendered here and in "Needs attention" — but the reason to
    // sequence them rather than just de-duplicate is that this widget's advice is *provisional*
    // while a question is open: answering one redirects the tag to a member and merges its
    // demand, so the largest remaining pile can genuinely change. "Mine 64 cobblestone" is
    // advice about a plan that may not survive the next click.
    //
    // Gated on OPEN_TAG alone, not the whole NEEDS_ATTENTION group. A BLOCKED node also needs
    // the user, but it does not make the rest of the plan provisional — its chain is known, it
    // simply has no source — so a plan that is merely blocked somewhere still has real work to
    // point at.
    //
    // Which questions count as making it provisional: the ones that could actually change the
    // answer, and no felt constant is needed to say which those are.
    //
    // The first cut suppressed the widget for *any* open question. On the real YAMS plan that
    // meant a 4-item choice between red sand and sand hid the whole widget on a build of
    // 400,000 items, which is not caution, it is noise. The obvious repair — "ignore questions
    // below N% of the plan" — invents exactly the kind of threshold MCO-490 exists to remove.
    //
    // There is a derived test instead. Next up claims one thing: the largest outstanding piece
    // of work. Answering a question redirects its tag to a member and merges that demand into
    // whatever else needs the member, so a question can only change that claim if the material
    // it decides could exceed the current top pick. Compare the two directly:
    //
    //     largest open question >= what Next up is currently pointing at   ->  provisional
    //
    // On YAMS the remaining questions are 4, 3 and 2 items against a top pick of 74,692, so the
    // widget speaks. Before the two large ones were answered, `#planks` at 110,824 would have
    // exceeded it and it would have stayed quiet. Conservative in the right direction — it
    // compares against the *unmerged* question quantity, so it errs towards silence — and it
    // needs no number anyone has to defend.
    //
    // MCO-410 (auto-resolving questions that barely affect the plan) is still worth doing; this
    // stops the tail being a UI problem in the meantime, without pre-empting how it answers.
    val readiness = ProjectReadiness.factsOf(resources, tasks)
    val cards = NextUpPick.cards(plan, progressMap, tasks, project.gatheringPosition, planHasGathering(plan, resources, tasks))
    val largestQuestion = plan?.activityList
        ?.filter { it.status == PlanNodeStatus.OPEN_TAG }
        ?.maxOfOrNull { it.quantity } ?: 0L
    val topPick = NextUpPick.of(plan, progressMap).firstOrNull()?.quantity ?: 0L
    val questionsFirst = largestQuestion > 0 && largestQuestion >= topPick
    // Everything gathered and every task ticked is an offer, not a state change: Seam cannot see
    // the build (MCO-737). "Not yet" hides it until the facts it was made on change.
    if (ProjectReadiness.isOffered(project, readiness)) readyToMarkDone(project, readiness)
    else if (!questionsFirst) nextUpWidget(project, cards, farmRuns, stackSizes)
    listLensContent(project, resources, tasks, plan, progressMap, measurements, pendingFarms, farmScaleThreshold, farmSuggestions, versionGaps, isWorldAdmin, farmDismissals, farmRuns, isRenewable, stackSizes, arrange)
}

/**
 * "Next up" — one move, with a way to ask for another.
 *
 * Every candidate is rendered and all but one hidden, so cycling is a class swap rather than a
 * round trip; there is no server state to keep and nothing to lose on a re-render. See
 * [NextUpPick] for why the order is what it is. A candidate is an item to gather or an open task
 * (MCO-737), in the order the plan stores them.
 */
private fun FlowContent.nextUpWidget(
    project: Project,
    cards: List<NextUpCard>,
    farmRuns: List<FarmRun>,
    stackSizes: StackSizes,
) {
    if (cards.isEmpty()) return

    div("next-up") {
        id = "next-up"
        div("next-up__head") {
            sectionHeading("NEXT UP")
            if (cards.size > 1) {
                ghostButton(small = true, classes = "next-up__shuffle") {
                    id = "next-up-shuffle"
                    type = ButtonType.button
                    +"Something else ↻"
                }
            }
        }
        cards.forEachIndexed { index, card ->
            div(if (index == 0) "next-up__card" else "next-up__card next-up__card--hidden") {
                attributes["data-next-up-index"] = index.toString()
                when (card) {
                    is NextUpCard.Gather -> {
                        val activity = card.activity
                        val figure = stackSizes.quantityOf(activity.item.id, activity.quantity).rounded()
                        div("next-up__what") {
                            // The 18px figure, rounded like a list row: "172 sb Iron Nugget" (MCO-707).
                            quantity(figure, classes = "next-up__qty")
                            a(classes = "next-up__item") {
                                href = "/worlds/${project.worldId}/projects/${project.id}" +
                                    "?drill=" + URLEncoder.encode(activity.item.id, StandardCharsets.UTF_8)
                                itemName(activity.item.id, activity.item.name, ItemSize.FEATURE)
                            }
                        }
                        div("next-up__why") {
                            // A figure in boxes is rounded, so the exact count leads the reason: "296,800 items."
                            if (figure.unit != null) +"${formatPlainCount(activity.quantity)} items. "
                            +NextUpPick.reasonFor(activity, index == 0, farmRuns)
                        }
                    }
                    is NextUpCard.TaskCard -> {
                        div("next-up__what") {
                            span("next-up__task") { +card.task.name }
                        }
                        div("next-up__why") {
                            val after = card.gatherAfter?.let {
                                "${stackSizes.quantityOf(it.item.id, it.quantity).rounded().toText()} of ${it.item.name}"
                            }
                            +NextUpPick.reasonFor(card, after)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The words of the Ready to mark done offer for [facts]: what is finished, and why it is still
 * only an offer. Gathering and tasks are named only when the project has them.
 */
internal fun readyOfferText(facts: ProjectReadiness.Facts): String {
    val done = when {
        facts.required > 0 && facts.tasksTotal > 0 ->
            "Everything is gathered and ${if (facts.tasksTotal == 1) "the task is" else "all ${facts.tasksTotal} tasks are"} ticked."
        facts.tasksTotal > 0 ->
            if (facts.tasksTotal == 1) "The task is ticked." else "All ${facts.tasksTotal} tasks are ticked."
        else -> "Everything is gathered."
    }
    return "$done Seam can't see the build, so it stays Building until you say it stands."
}

/**
 * Next up when the project is ready (MCO-737): the offer to mark it done, with Not yet. Mark done
 * is the one state change Seam asks the player for and never makes itself. It goes through the
 * ordinary state route, so the event and the demand invalidation are the same as the header's.
 */
private fun FlowContent.readyToMarkDone(project: Project, facts: ProjectReadiness.Facts) {
    val base = "/worlds/${project.worldId}/projects/${project.id}"
    div("next-up next-up--ready") {
        id = "next-up"
        div("next-up__head") { sectionHeading("NEXT UP") }
        div("next-up__card") {
            div("next-up__what") { span("next-up__task") { +"Ready to mark done." } }
            div("next-up__why") { +readyOfferText(facts) }
            div("next-up__actions") {
                primaryButton(small = true) {
                    id = "ready-mark-done"
                    type = ButtonType.button
                    hxPatch("$base/meta/state")
                    attributes["hx-vals"] = """{"state":"DONE","refresh":"true"}"""
                    hxSwap("none")
                    +"Mark done"
                }
                ghostButton(small = true) {
                    id = "ready-not-yet"
                    type = ButtonType.button
                    hxPost("$base/plan/ready/dismiss")
                    hxTarget("#project-content")
                    hxSwap("outerHTML")
                    +"Not yet"
                }
            }
        }
    }
}

/**
 * Whether the plan has a Gathering block: when there is a plan, anything to gather is defined, or
 * there are no tasks either (so an empty project keeps its empty state). One answer for the panel
 * and for Next up, so they place the block the same way.
 */
internal fun planHasGathering(plan: GatheringPlan?, resources: List<ResourceGatheringItem>, tasks: List<ActionTask>): Boolean =
    plan != null || resources.isNotEmpty() || tasks.isEmpty()

/**
 * The List lens. Renders two resolutions of the same plan behind a client-side toggle
 * (MCO-226): the work list (the engine's full breakdown — what you actually work from) and
 * "What I need" (the targets the user defined, where demand is added and edited). Both bodies
 * are rendered; the toggle shows one at a time and its choice is persisted in sessionStorage so
 * it survives #project-content re-renders (e.g. the inline variant pick, which re-renders the
 * whole list via origin=list). The Tasks section sits below both and is always visible.
 */
private fun FlowContent.listLensContent(
    project: Project,
    resources: List<ResourceGatheringItem>,
    tasks: List<ActionTask>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int> = emptyMap(),
    /** What tagged chests hold, by item id (MCO-539). Empty where nothing is tagged. */
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    pendingFarms: List<PendingFarmSupply> = emptyList(),
    farmScaleThreshold: Int = World.DEFAULT_FARM_SCALE_THRESHOLD,
    farmSuggestions: List<FarmSuggestion> = emptyList(),
    /** Stored ids this world's Minecraft version has no catalog entry for (MCO-157). */
    versionGaps: Set<String> = emptySet(),
    isWorldAdmin: Boolean = false,
    /** Farm-scale demand this world has decided against (MCO-407). */
    farmDismissals: List<FarmDismissal> = emptyList(),
    /** How long each farm runs for this plan (MCO-604); empty draws Collect as one panel, as before. */
    farmRuns: List<FarmRun> = emptyList(),
    /** Whether a farm can make an item in this world's version (MCO-565). Required: a default here is how a caller would bring tuff back. */
    isRenewable: (String) -> Boolean,
    stackSizes: StackSizes,
    /** The plan is in Arrange mode: every task and the Gathering block carry up and down buttons (MCO-736). */
    arrange: Boolean = false,
) {
    // Resolution toggle (client-side; plan-view.js applies the persisted choice, "breakdown" by default).
    listResolutionToggle()

    // "What I need" — the defined targets, with the add/upload definition controls.
    // Hidden until asked for; the server renders the default so the page does not flash.
    div("list-resolution-view list-resolution-view--hidden") {
        id = "list-targets-view"
        attributes["data-resolution-view"] = "targets"

        div("project-detail__section") {
            div("project-detail__section-header") {
                sectionHeading("Resources")
                div("project-detail__section-actions") {
                    ghostButton(small = true) {
                        id = "plan-upload-schematic-btn"
                        type = ButtonType.button
                        attributes["onclick"] =
                            "document.getElementById('resource-schematic-modal')?.showModal()"
                        +"Upload schematic"
                    }
                    secondaryButton(small = true, classes = "plan-add-resource-btn") {
                        id = "plan-add-resource-btn"
                        type = ButtonType.button
                        +"+ Add resource"
                    }
                }
            }

            // Add resource form (hidden by default via JS)
            div("plan-add-resource-form") {
                id = "plan-add-resource-form"
                form {
                    id = "plan-resource-form"
                    div("plan-add-resource-form__fields") {
                        div("plan-add-resource-form__field plan-add-resource-form__field--item item-search-combo") {
                            label("plan-add-resource-form__label") {
                                htmlFor = "plan-item-search"
                                +"Item"
                            }
                            div("item-search-field") {
                                input(type = InputType.text, classes = "form-control item-search-input") {
                                    id = "plan-item-search"
                                    placeholder = "Search items by name..."
                                    autoComplete = "off"
                                    hxGet("/items/search")
                                    hxTrigger("input changed delay:300ms")
                                    hxTarget("#plan-item-search-results")
                                    hxSwap("innerHTML")
                                    attributes["hx-vals"] = "js:{q: this.value}"
                                }
                                div("item-search-results") {
                                    id = "plan-item-search-results"
                                }
                            }
                            hiddenInput(classes = "item-search-selected-id") {
                                id = "plan-selected-item-id"
                                name = "requiredItemId"
                            }
                        }
                        div("plan-add-resource-form__field plan-add-resource-form__field--qty") {
                            label("plan-add-resource-form__label") {
                                htmlFor = "plan-item-amount"
                                +"Quantity"
                            }
                            input(type = InputType.number, classes = "form-control") {
                                id = "plan-item-amount"
                                name = "requiredAmount"
                                min = "1"
                                max = "2000000000"
                                value = "1"
                            }
                        }
                        div("plan-add-resource-form__actions") {
                            primaryButton(small = true) {
                                id = "plan-add-resource-submit"
                                type = ButtonType.button
                                +"Add"
                            }
                            ghostButton(small = true) {
                                id = "plan-add-resource-cancel"
                                type = ButtonType.button
                                +"Cancel"
                            }
                        }
                    }
                }
            }

            // Resource table + ignored section — always rendered as HTMX swap target
            planResourcesArea(project.worldId, project.id, resources, plan, measurements)

            // Schematic upload modal
            resourceSchematicModal(project.worldId, project.id, resources.count { it.required > 0 && !it.ignored })
        }
    }

    planPanel(project, resources, tasks, plan, arrange) {
        // The work list — the engine's full dependency breakdown (grouped activities). It is the
        // Gathering block of the plan (MCO-736), and the default since MCO-481.
        div("list-resolution-view") {
            id = "list-breakdown-view"
            attributes["data-resolution-view"] = "breakdown"

            gatheringPlanSections(
                project, plan, progressMap,
                measurements = measurements,
                pendingFarms = pendingFarms, farmScaleThreshold = farmScaleThreshold,
                farmSuggestions = farmSuggestions, versionGaps = versionGaps,
                isWorldAdmin = isWorldAdmin, farmDismissals = farmDismissals, farmRuns = farmRuns, isRenewable = isRenewable,
                stackSizes = stackSizes,
            )
        }
    }
}

/**
 * The PLAN panel (MCO-736): the project's tasks and its Gathering block as one ordered list, in
 * the order [PlanOrder] reads from storage. Done tasks fold into one line, except in Arrange mode,
 * where every task is listed so a press always moves something you can see.
 *
 * A project with only tasks has no Gathering block: the block shows when there is a plan, when
 * anything is defined to gather, or when there are no tasks either (so the empty state stays).
 */
private fun FlowContent.planPanel(
    project: Project,
    resources: List<ResourceGatheringItem>,
    tasks: List<ActionTask>,
    plan: GatheringPlan?,
    arrange: Boolean,
    gathering: FlowContent.() -> Unit,
) {
    val hasGathering = planHasGathering(plan, resources, tasks)
    val items = PlanOrder.of(tasks, project.gatheringPosition, hasGathering)
    val base = "/worlds/${project.worldId}/projects/${project.id}"
    val done = tasks.filter { it.completed }

    div("project-detail__section plan-panel") {
        id = "plan-panel"
        div("project-detail__section-header") {
            sectionHeading("PLAN")
            if (items.size > 1) {
                ghostButton(small = true, classes = "plan-panel__arrange") {
                    id = "plan-arrange-toggle"
                    type = ButtonType.button
                    hxGet("$base/detail-content" + if (arrange) "" else "?arrange=true")
                    hxTarget("#project-content")
                    hxSwap("outerHTML")
                    +(if (arrange) "Done arranging" else "Arrange")
                }
            }
        }
        div {
            id = "project-progress"
            if (tasks.isNotEmpty()) {
                progressBar(done.size, tasks.size)
                p("project-detail__overall-progress-label") {
                    +"${done.size} of ${tasks.size} tasks completed"
                }
            }
        }
        if (!arrange && done.isNotEmpty()) {
            details("plan-panel__done") {
                id = "plan-done-fold"
                summary("plan-panel__done-summary") {
                    +"${done.size} done: ${done.joinToString(", ") { it.name }}"
                    span("plan-panel__done-show") { +"Show" }
                }
                ul("task-list") {
                    done.forEach { task -> li { taskRowItem(project.worldId, project.id, task) } }
                }
            }
        }
        ul("task-list plan-panel__items") {
            id = "task-list"
            items.forEachIndexed { index, item ->
                when (item) {
                    is PlanItem.Task -> if (arrange || !item.task.completed) {
                        li {
                            taskRowItem(project.worldId, project.id, item.task, leading = if (arrange) {
                                { arrangeButtons("$base/tasks/${item.task.id}/move", index, items.lastIndex, item.task.name) }
                            } else null)
                        }
                    }
                    PlanItem.Gathering -> li("plan-panel__item plan-panel__item--gathering") {
                        if (arrange) arrangeButtons("$base/plan/order/gathering", index, items.lastIndex, "Gathering")
                        gathering()
                    }
                }
            }
        }
        addTaskInline(project.worldId, project.id)
    }
}

/** The up and down buttons of one stop in Arrange mode. Each press is one request; an end's button is disabled. */
private fun FlowContent.arrangeButtons(url: String, index: Int, last: Int, what: String) {
    div("plan-panel__arrange-buttons") {
        listOf("up" to "↑", "down" to "↓").forEach { (direction, arrow) ->
            ghostButton(small = true, classes = "plan-panel__move plan-panel__move--$direction") {
                type = ButtonType.button
                attributes["aria-label"] = "Move $what $direction"
                if ((direction == "up" && index == 0) || (direction == "down" && index == last)) disabled = true
                hxPatch("$url?direction=$direction")
                hxTarget("#project-content")
                hxSwap("outerHTML")
                +arrow
            }
        }
    }
}

/**
 * The door between the two List-lens resolutions (MCO-226). Plain buttons wired by
 * plan-view.js (no server round-trip — both views are already in the DOM); the choice is
 * persisted per project in sessionStorage, so it survives #project-content re-renders.
 *
 * Not a pair of tabs any more. Two equal tabs said the lists were equal, and they are not: the
 * work list is what you work from, and "What I need" is where you go to change what it is made
 * of. So the toggle is one quiet button, offering whichever view is not showing.
 */
private fun FlowContent.listResolutionToggle() {
    div("list-resolution") {
        ghostButton(small = true, classes = "list-resolution__option") {
            type = ButtonType.button
            attributes["data-resolution"] = "targets"
            +"What I need · edit the list"
        }
        ghostButton(small = true, classes = "list-resolution__option") {
            type = ButtonType.button
            attributes["data-resolution"] = "breakdown"
            hidden = true
            +"← Back to the work list"
        }
    }
}

/**
 * Renders the grouped activity list from the plan, or a fallback when the plan
 * could not be derived.
 *
 * - null plan (nothing defined yet, all collected, or no ingested graph):
 *   renders the empty/definition state.
 * - plan provided: renders sections grouped by ActivityGroup.
 */
fun FlowContent.gatheringPlanSections(
    project: Project,
    plan: GatheringPlan?,
    progressMap: Map<String, Int> = emptyMap(),
    /** What tagged chests hold, by item id (MCO-539). */
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    pendingFarms: List<PendingFarmSupply> = emptyList(),
    farmScaleThreshold: Int = World.DEFAULT_FARM_SCALE_THRESHOLD,
    farmSuggestions: List<FarmSuggestion> = emptyList(),
    /** Stored ids this world's Minecraft version has no catalog entry for (MCO-157). */
    versionGaps: Set<String> = emptySet(),
    isWorldAdmin: Boolean = false,
    /** Farm-scale demand this world has decided against (MCO-407). */
    farmDismissals: List<FarmDismissal> = emptyList(),
    /** How long each farm runs for this plan (MCO-604); empty draws Collect as one panel, as before. */
    farmRuns: List<FarmRun> = emptyList(),
    /** Whether a farm can make an item in this world's version (MCO-565). Required: a default here is how a caller would bring tuff back. */
    isRenewable: (String) -> Boolean,
    stackSizes: StackSizes,
) {
    if (plan == null) {
        // Empty state — no resources yet or all collected
        emptyState(
            heading = "No gathering plan yet",
            body = "Add what the build needs, and the plan is worked out from it.",
            id = "plan-empty-state",
        ) {
            // The work list opens first and has no add controls of its own, so an empty one is the
            // place a new project starts from: this is the same door as the toggle's (plan-view.js).
            secondaryButton(small = true, classes = "list-resolution__option") {
                type = ButtonType.button
                attributes["data-resolution"] = "targets"
                +"Add resources"
            }
        }
        return
    }

    val byGroup = plan.activityList.groupBy { it.group }
    val groupOrder = ActivityGroup.values()
    val nodeIngredients = buildNodeIngredients(plan)
    val feedsLabels = buildFeedsLabels(plan)
    // One rule, three readings: the roll-up's lines, the badge on every work row, and what the
    // ignored fold is currently suppressing. A dismissed item is not classified at all, so none
    // of the three can disagree about it (MCO-407).
    val dismissedIds = farmDismissals.mapTo(mutableSetOf()) { it.itemId }
    val farmScale = FarmScaleDemands.of(plan, farmScaleThreshold, dismissedIds, isRenewable)
    val farmScaleIds = farmScale.mapTo(mutableSetOf()) { it.itemId }
    val suppressed = FarmScaleDemands.dismissedIn(plan, farmScaleThreshold, dismissedIds, isRenewable)
    val planTotal = plan.activityList.sumOf { it.quantity }

    div {
        id = "gathering-plan-sections"

        // Once for the page, not once per section. GATHER and SMELT both carrying chest counts is
        // normal, and repeating the sentence does not make it two different facts.
        val followed = measurements.followed
        if (followed != null) {
            // The only place the mode is said in words a touch screen can read: the rows' own
            // explanation is a title, and titles do not show without a pointer (MCO-540).
            p("work-panel__provenance work-panel__provenance--followed") {
                +"Counted from ${if (followed.containerCount == 1) "1 tagged chest" else "${followed.containerCount} tagged chests"}"
                +". Counts can't be typed here. "
                a(href = Link.Worlds.world(project.worldId).project(project.id).settings().to) {
                    +"Change in settings"
                }
            }
        } else if (plan.activityList.any { (measurements[it.item.id]?.containerCount ?: 0) > 0 }) {
            p("work-panel__provenance") {
                +"Chest counts come from containers tagged in game with the Seam mod."
            }
        }
        // Someone who walks to the storage and finds boxes gone needs to know who to ask, and that
        // the counts are not wrong for it (MCO-548).
        if (measurements.carried.isNotEmpty()) {
            p("work-panel__provenance") {
                +carriedText(measurements.carried)
            }
        }

        // Above the work sections on purpose: this is not a step in the plan, it is the answer
        // to "what should I build first", and it is what turns one import into a roadmap.
        //
        // pendingFarms is what the Prerequisites section at the bottom renders, so a roll-up line
        // is labelled with a farm exactly when that section says the farm comes first (MCO-542).
        farmScaleSection(
            farmScale, farmSuggestions, farmScaleThreshold, project.worldId, project.id, isWorldAdmin,
            farmDismissals, suppressed,
            PlannedFarmAnswers.of(
                plan, farmScale, pendingFarms,
                shownOnDesigns = farmSuggestions.flatMapTo(mutableSetOf()) { it.itemIds },
            ),
        )

        groupOrder.forEach { group ->
            val activities = byGroup[group] ?: return@forEach
            if (activities.isEmpty()) return@forEach

            // Independent groups (raw activities with no intra-group ingredient edges) sort
            // biggest-pile-first so gathering is prioritised by quantity. Smelt/Craft keep the
            // engine's topological order so an ingredient still precedes what it builds.
            val ordered = if (group in QUANTITY_SORTED_GROUPS) {
                activities.sortedWith(compareByDescending<Activity> { it.quantity }.thenBy { it.item.name })
            } else {
                activities
            }

            if (group == ActivityGroup.COLLECT_SUPPLIED && farmRuns.isNotEmpty()) {
                div("project-detail__section") {
                    collectSection(
                        project.worldId, project.id, ordered, farmRuns,
                        // The section-wide split, so a line is a row or a chip for the same reason
                        // it was before the lines were grouped by farm.
                        leadIds = ActivitySectionLayout.of(ordered, planTotal).lead.mapTo(mutableSetOf()) { it.item.id },
                        hasChests = measurements.followed != null ||
                            ordered.any { (measurements[it.item.id]?.containerCount ?: 0) > 0 },
                        stateOf = { workRowStateOf(it, progressMap, nodeIngredients, feedsLabels, farmScaleIds, measurements, stackSizes) },
                        rest = { lines ->
                            workSection(project, lines, progressMap, nodeIngredients, feedsLabels, farmScaleIds, planTotal, measurements, stackSizes)
                        },
                    )
                }
                return@forEach
            }

            div("project-detail__section") {
                sectionHeading(groupLabel(group), level = 3)
                if (group == ActivityGroup.NEEDS_ATTENTION) {
                    needsAttentionList(project, ordered, versionGaps)
                } else {
                    workSection(
                        project,
                        ordered,
                        progressMap,
                        nodeIngredients,
                        feedsLabels,
                        farmScaleIds,
                        planTotal,
                        measurements,
                        stackSizes,
                    )
                }
            }
        }

        pendingFarmNotice(project.worldId, pendingFarms)
    }

    // Outside the group loop on purpose. It was first rendered inside the NEEDS_ATTENTION
    // section, which only exists when that group has activities — so the moment assumptions
    // cleared the *last* open question the disclosure vanished with it. That is precisely the
    // case it exists for: a plan with no questions left because several were answered for you is
    // the one where "answered for you" most needs saying.
    assumedChoices(project, plan.assumptions)
}


/**
 * One work section: a panel of 40px lines, with the small jobs as chips in its footer.
 *
 * Two folds do different jobs here and both are needed. [ActivitySectionLayout] decides *which*
 * lines are worth a row — the Craft section is 440 rows and seventeen of them carry 90% of the
 * material. The tail it folds away is not hidden behind a toggle any more but rendered as
 * tick-off chips, because "1 Black Terracotta" is a real errand that wants ticking and not a row
 * with six steppers on it.
 *
 * Both halves keep the order they arrived in, so Smelt and Craft still read ingredients-first.
 */
private fun FlowContent.workSection(
    project: Project,
    ordered: List<Activity>,
    progressMap: Map<String, Int>,
    nodeIngredients: Map<String, String>,
    feedsLabels: Map<String, FeedsLabel>,
    farmScaleIds: Set<String>,
    planTotal: Long,
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    stackSizes: StackSizes,
) {
    val split = ActivitySectionLayout.of(ordered, planTotal)
    fun stateOf(activity: Activity) =
        workRowStateOf(activity, progressMap, nodeIngredients, feedsLabels, farmScaleIds, measurements, stackSizes)

    // Each work row is its own grid, so an `auto` column is sized per row — a chip on one line
    // shrinks that line's name column and drags every column after it left. The chests column is
    // therefore a fixed width, and reserved only when this section has something to put in it, so
    // a project with nothing tagged does not pay 165px of name for an empty column.
    // A storage-tracked project fills it on every row, with where each count comes from (MCO-540).
    val hasChests = measurements.followed != null ||
        ordered.any { (measurements[it.item.id]?.containerCount ?: 0) > 0 }

    div("work-panel" + if (hasChests) " work-panel--chests" else "") {
        split.lead.forEach { activity ->
            workRowCollapsed(project.worldId, project.id, stateOf(activity))
        }

        if (split.folded.isNotEmpty()) {
            smallJobsStrip(project.worldId, project.id, split.folded.map(::stateOf))
        }
    }
}

/** How many chips before the strip itself becomes the wall it is replacing. */
private const val SMALL_JOB_CHIPS = 24

/**
 * The footer band: everything too small to deserve a line, as chips you tick as you pass.
 *
 * A chip is the whole tick target — no steppers, because a job of three wool has no use for
 * `-1728`. Craft's tail is 439 of these, so the strip caps itself and says how many it is not
 * showing rather than becoming a second wall.
 */
private fun FlowContent.smallJobsStrip(worldId: Int, projectId: Int, jobs: List<WorkRowState>) {
    val shown = jobs.take(SMALL_JOB_CHIPS)
    val hidden = jobs.size - shown.size

    div("small-jobs") {
        // "Tick off as you go" is an instruction a tracked project's chips cannot follow.
        val followed = jobs.firstOrNull()?.followed != null
        span("small-jobs__label") { +(if (followed) "Small jobs · counted from chests" else "Small jobs · tick off as you go") }
        div("small-jobs__chips") {
            shown.forEach { smallJobChip(worldId, projectId, it) }
            if (hidden > 0) {
                details("small-jobs__rest") {
                    summary {
                        span(buttonClasses(ButtonVariant.GHOST, small = true)) { +"$hidden more" }
                    }
                    div("small-jobs__chips") {
                        jobs.drop(SMALL_JOB_CHIPS).forEach { smallJobChip(worldId, projectId, it) }
                    }
                }
            }
        }
    }
}


/**
 * "Worth a farm" — the farm-scale demand and what to build for it, as one list.
 *
 * MCO-401 shipped the quantities; MCO-294 added the designs that cover them. They were briefly
 * two sections and that was wrong: on a real plan the bank answered ten of ten lines, so the
 * second section reprinted the first one's numbers under different headings. A design and the
 * demand it covers are one fact, so they are one row.
 *
 * The order is the message, as it was before: most work removed first, and the top line is
 * where to start. Designs lead because a line you can answer by importing something is a
 * cheaper decision than a line you cannot.
 *
 * The tail is the point of the section as much as the head. A farm-scale material with no
 * design is not a gap in the feature — it is the honest answer that you will be farming this
 * one yourself, and it is where the bank is worth growing. It keeps the plain quantity-and-name
 * shape the whole roll-up used to have.
 *
 * Coverage runs deeper than the roll-up's own lines: the roll-up is RAW_GATHER leaves, and a
 * design that produces iron ingots removes the *ore* below them. That ore is a roll-up line, so
 * it appears under the design that removes it rather than orphaned in the tail claiming nobody
 * can help with it.
 *
 * A line a farm project in this world will produce is not undesigned either (MCO-542). It is
 * still work until that farm runs, so it stays on the panel, named against the farm, but folded:
 * the decision it asked for has been taken, and six of them unfolded is most of the panel.
 */
private fun FlowContent.farmScaleSection(
    demands: List<FarmScaleDemand>,
    suggestions: List<FarmSuggestion>,
    threshold: Int,
    worldId: Int,
    projectId: Int,
    /** Gates both routes into world-level judgement here: the threshold link and dismissal. */
    isWorldAdmin: Boolean,
    dismissals: List<FarmDismissal> = emptyList(),
    /** The dismissed lines this plan would otherwise be showing, for the ignored fold. */
    suppressed: List<FarmScaleDemand> = emptyList(),
    /** Roll-up lines the farms this project waits on will answer (MCO-542). */
    planned: List<PlannedFarmAnswer> = emptyList(),
) {
    // The dismissals keep the section alive on their own: a panel with nothing left to say is
    // still the only place the decision can be taken back.
    if (demands.isEmpty() && suggestions.isEmpty() && dismissals.isEmpty()) return

    val answered = suggestions.flatMapTo(mutableSetOf()) { it.itemIds }
    val answeredByFarms = planned.answeredIds()
    val unanswered = demands.filter { it.itemId !in answered && it.itemId !in answeredByFarms }

    div("plan-farm-scale") {
        id = "plan-farm-scale"
        sectionHeading("Worth a farm", level = 3)
        p("plan-farm-scale__lead") {
            if (demands.isEmpty() && suggestions.isEmpty()) {
                +"Nothing in this plan is above "
            } else {
                +"${demands.size} raw ${if (demands.size == 1) "material needs" else "materials need"} more than "
            }
            // The number is the judgement this whole list rests on, so it is the thing to edit:
            // disagreeing with the list means disagreeing with the threshold. Admin-only, matching
            // how every other route to world settings is gated (settingsHref in Navigation.kt) —
            // a link that 403s is worse than no link.
            if (isWorldAdmin) {
                a(classes = "plan-farm-scale__threshold") {
                    href = "/worlds/$worldId/settings"
                    title = "Change this world's farm-scale threshold"
                    +"%,d".format(Locale.ROOT, threshold)
                }
            } else {
                +"%,d".format(Locale.ROOT, threshold)
            }
            // Counted apart because they are different news: a design is a decision still to
            // take, a farm project is one already taken. The two never share a line — a line on
            // a design row is left out of the fold (PlannedFarmAnswers).
            val byFarms = demands.count { it.itemId in answeredByFarms }
            val byDesigns = demands.count { it.itemId in answered }
            when {
                demands.isEmpty() && suggestions.isEmpty() -> +"."
                suggestions.isEmpty() && planned.isEmpty() -> +". Each is a candidate for its own farm project."
                planned.isEmpty() -> +". Your designs cover $byDesigns of them."
                suggestions.isEmpty() -> +". Farm projects in this world cover $byFarms of them."
                // Designs first, in the order the panel shows them.
                else -> +". Your designs cover $byDesigns of them; farm projects in this world cover $byFarms."
            }
        }

        // One form around every design so a batch is one submit (MCO-459). A plain POST, not
        // HTMX: the wizard it opens is a sequence of full pages, and swapping a fragment in
        // would leave the plan underneath claiming demand the first step is about to answer.
        //
        // Guarded on there being designs at all: this section also renders for a plan whose
        // farm-scale demand nothing in the bank answers, and an empty form with a live submit
        // is a button that does nothing.
        //
        // Importing is admin-only (MCO-626), so a member sees the same designs as a list, with
        // nothing to tick and no submit.
        if (suggestions.isNotEmpty() && !isWorldAdmin) div("plan-farm-scale__batch") {
            FarmSuggestionChoices.of(suggestions).forEach { choice ->
                designChoice(choice, worldId, projectId, isWorldAdmin = false)
            }
        }
        if (suggestions.isNotEmpty() && isWorldAdmin) form(classes = "plan-farm-scale__batch") {
            method = FormMethod.post
            action = "/worlds/$worldId/projects/$projectId/farm-suggestions/import"

            // Grouped, not listed (MCO-483): designs covering the same demand are a choice.
            FarmSuggestionChoices.of(suggestions).forEach { choice ->
                designChoice(choice, worldId, projectId, isWorldAdmin)
            }

            div("plan-farm-scale__batch-actions") {
                primaryButton(small = true, classes = "plan-farm-scale__batch-submit") {
                    type = ButtonType.submit
                    +"Review selected designs"
                }
                span("plan-farm-scale__batch-hint") {
                    +"Reviewed one at a time, then back to this plan."
                }
            }
        }

        if (unanswered.isNotEmpty()) {
            div("plan-farm-scale__unanswered") {
                // The label separates answered from unanswered. With nothing answered there is
                // nothing to separate, and the section is exactly the roll-up MCO-401 shipped —
                // so it says nothing rather than heading a list that is the whole list.
                if (suggestions.isNotEmpty() || planned.isNotEmpty()) {
                    span("plan-farm-scale__group-label") { +"No design yet" }
                }
                div("plan-farm-scale__list") {
                    unanswered.forEach { demand ->
                        farmScaleDemandLine(
                            worldId, projectId, demand.itemId, demand.itemName, demand.quantity,
                            canDismiss = isWorldAdmin,
                        )
                    }
                }
            }
        }

        plannedFarmAnswers(worldId, projectId, planned)

        dismissedFarmDemands(worldId, projectId, dismissals, suppressed, canRestore = isWorldAdmin)
    }
}

/**
 * The roll-up lines farm projects in this world already answer, folded (MCO-542).
 *
 * Named rather than hidden: the quantity is still gathering until the farm runs, which is what
 * the Prerequisites section says further down. Not dismissible — "we are not farming this" is the
 * wrong answer for a line a farm project exists for, and the panel should not offer it.
 */
private fun FlowContent.plannedFarmAnswers(worldId: Int, projectId: Int, planned: List<PlannedFarmAnswer>) {
    if (planned.isEmpty()) return
    val lines = planned.sumOf { it.itemIds.size }

    details("plan-farm-scale__planned") {
        summary {
            span(buttonClasses(ButtonVariant.GHOST, small = true, classes = "plan-farm-scale__planned-toggle")) {
                span("plan-farm-scale__planned-toggle--closed") {
                    +"$lines answered by ${if (planned.size == 1) "a farm project" else "farm projects"} ▾"
                }
                span("plan-farm-scale__planned-toggle--open") { +"Hide answered ▴" }
            }
        }
        div("plan-farm-scale__planned-list") {
            planned.forEach { farm ->
                div("plan-farm-scale__planned-farm") {
                    p("plan-farm-scale__planned-head") {
                        +"Solved when "
                        a(classes = "plan-farm-scale__planned-project") {
                            href = Link.Worlds.world(worldId).project(farm.projectId).to
                            +farm.projectName
                        }
                        +" is done"
                    }
                    div("plan-farm-scale__list") {
                        farm.makes.forEach { demand ->
                            farmScaleDemandLine(worldId, projectId, demand.itemId, demand.itemName, demand.quantity)
                        }
                        // The farm does not make these, so the line says what it does make that
                        // they feed — "the iron farm makes ore" is the claim this must never print.
                        farm.alsoRemoves.forEach { knockOn ->
                            farmScaleDemandLine(
                                worldId, projectId, knockOn.demand.itemId, knockOn.demand.itemName,
                                knockOn.demand.quantity,
                                note = "only feeds ${knockOn.feeds.joinToString(" and ")}, which this farm makes",
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * One line of the roll-up: how much, of what, and the way out of being asked about it (MCO-407).
 *
 * Every line in the panel is rendered by this — the ones with a design under them and the ones
 * without — because "I have decided against this" applies to both, and a control that only some
 * lines carry reads as a control that means something different on each.
 */
private fun FlowContent.farmScaleDemandLine(
    worldId: Int,
    projectId: Int,
    itemId: String,
    itemName: String,
    quantity: Long,
    rateLabel: String? = null,
    canDismiss: Boolean = false,
    /** Why this line is here, when it is not the obvious reading — a knock-on (MCO-542). */
    note: String? = null,
) {
    div(if (note == null) "plan-farm-scale__item" else "plan-farm-scale__item plan-farm-scale__item--noted") {
        span("plan-farm-scale__quantity") { +"%,d".format(Locale.ROOT, quantity) }
        itemName(itemId, itemName, nameClasses = "plan-farm-scale__name")
        rateLabel?.let { label -> span("plan-farm-scale__rate") { +label } }
        note?.let { text -> span("plan-farm-scale__note") { +text } }
        if (canDismiss) {
            ghostButton(small = true, classes = "plan-farm-scale__dismiss") {
                // type=button, because half of these lines sit inside the batch import form and
                // a default submit would open the review wizard instead.
                type = ButtonType.button
                // A POST from inside a form carries the form's ticked designs too. The dismissal
                // reads nothing from the body (handleDismissFarmSuggestion), so they are ignored;
                // htmx 4 has no hx-params to leave them out.
                hxPost(farmDismissalHref(worldId, projectId, itemId))
                // The whole plan, not this line: a dismissal takes a roll-up line, possibly a
                // design row with it, and a badge on a work row several sections down — one
                // decision, so one swap. Matches the id gatheringPlannerFragment renders.
                hxTarget("#project-content")
                hxSwap("outerHTML")
                title = "Stop suggesting a farm for $itemName in this world"
                +"Dismiss"
            }
        }
    }
}

/**
 * The dismissed items, folded away but never gone (MCO-407).
 *
 * A dismissal is permanent until it is taken back, which is only defensible if taking it back is
 * findable — so this lists **every** dismissal the world holds, not only the ones this plan
 * would be showing. The one it shows against each is today's demand beside the demand it was
 * dismissed at: an item whose demand has since multiplied says so here, where the undo is,
 * rather than reappearing in the roll-up on its own and needing to be dismissed twice.
 */
private fun FlowContent.dismissedFarmDemands(
    worldId: Int,
    projectId: Int,
    dismissals: List<FarmDismissal>,
    suppressed: List<FarmScaleDemand>,
    canRestore: Boolean,
) {
    if (dismissals.isEmpty()) return
    val stillDemanded = suppressed.associate { it.itemId to it.quantity }

    details("plan-farm-scale__dismissed") {
        summary {
            span(buttonClasses(ButtonVariant.GHOST, small = true, classes = "plan-farm-scale__dismissed-toggle")) {
                span("plan-farm-scale__dismissed-toggle--closed") {
                    +"${dismissals.size} dismissed ▾"
                }
                span("plan-farm-scale__dismissed-toggle--open") { +"Hide dismissed ▴" }
            }
        }
        div("plan-farm-scale__dismissed-list") {
            dismissals.forEach { dismissal ->
                div("plan-farm-scale__dismissed-item") {
                    itemName(dismissal.itemId, dismissal.itemName, nameClasses = "plan-farm-scale__dismissed-name")
                    dismissalNote(dismissal, stillDemanded[dismissal.itemId])
                    if (canRestore) {
                        ghostButton(small = true, classes = "plan-farm-scale__restore") {
                            type = ButtonType.button
                            hxDelete(farmDismissalHref(worldId, projectId, dismissal.itemId))
                            hxTarget("#project-content")
                            hxSwap("outerHTML")
                            title = "Suggest a farm for ${dismissal.itemName} again"
                            +"Restore"
                        }
                    }
                }
            }
        }
    }
}

/** How much this world still wants of a dismissed item, against how much it wanted then. */
private fun FlowContent.dismissalNote(dismissal: FarmDismissal, currentQuantity: Long?) {
    val at = dismissal.quantityAtDismissal
    when {
        currentQuantity == null ->
            span("plan-farm-scale__dismissed-note") { +"not farm-scale in this plan" }

        currentQuantity == at ->
            span("plan-farm-scale__dismissed-note") { +"%,d here".format(Locale.ROOT, currentQuantity) }

        // Ten times the demand is a different decision from the one that was made; two times is
        // already worth a glance. Marked rather than acted on — nothing here un-dismisses itself.
        at > 0 && currentQuantity >= at * 2 ->
            span("plan-farm-scale__dismissed-note plan-farm-scale__dismissed-note--grown") {
                +"%,d here now, dismissed at %,d".format(Locale.ROOT, currentQuantity, at)
            }

        else ->
            span("plan-farm-scale__dismissed-note") {
                +"%,d here, dismissed at %,d".format(Locale.ROOT, currentQuantity, at)
            }
    }
}

/** The dismissal endpoint for one item — POST to dismiss, DELETE to take it back. */
internal fun farmDismissalHref(worldId: Int, projectId: Int, itemId: String): String =
    "/worlds/$worldId/projects/$projectId/farm-suggestions/dismissals/" +
        URLEncoder.encode(itemId, StandardCharsets.UTF_8).replace("+", "%20")

/**
 * One demand, the design to build for it, and the designs that would do instead (MCO-294, MCO-483).
 *
 * **One row per design, not per item.** A farm makes several things: the bank's stick producer
 * is the Witch Hut Farm, already the answer for 63,213 redstone. A row per item would name that
 * one design three times and invite building a witch hut "for sticks". See
 * [app.mcorg.pipeline.resources.FarmSuggestions] for the matching rules and for why coverage
 * deliberately under-claims.
 *
 * **And one row per demand, not per design.** Two ice farms covering the same 20,611 Ice were two
 * peer rows with two checkboxes under "Review selected designs", which reads as "build both".
 * They are one job with two answers, so the recommendation takes the row and the rest sit behind
 * a fold that says what they are. [app.mcorg.pipeline.resources.FarmSuggestionChoices] owns the
 * grouping key and the ranking; this only renders the reason it produced.
 *
 * The hours figure is the one number that changes a decision. Most designs cover their demand in
 * minutes — it is the rare multi-hour line that says a farm is a project rather than an
 * afternoon — so the rate shows where it is known and is quietly absent where the author never
 * measured it (a null rate is meaningful here, not missing data).
 *
 * The action is the review screen, not a direct create: import decides what to gather and
 * whether the farm already exists (MCO-457), and neither is this list's to answer for the user.
 */
private fun FlowContent.designChoice(
    choice: FarmSuggestionChoice,
    worldId: Int,
    projectId: Int,
    isWorldAdmin: Boolean,
) {
    val recommended = choice.recommended

    div("plan-farm-scale__design") {
        // Scopes the one-of-N rule to this demand. The value is never used as a selector — see
        // farm-suggestions.js, which walks up to the nearest wrapper carrying the attribute.
        attributes["data-farm-choice"] = choice.key

        div("plan-farm-scale__design-head") {
            designSelect(recommended, selectable = isWorldAdmin)
            a(classes = "plan-farm-scale__design-link") {
                href = Link.Ideas.single(recommended.ideaId)
                title = "Open ${recommended.ideaName}"
                +"View design"
            }
        }

        // Why this one leads, in the row rather than in the ranking code. A 1.4% rate difference
        // decided the ice farms; unstated, that is an arbitrary answer dressed as advice.
        recommendationNote(choice)?.let { note -> p("plan-farm-scale__why") { +note } }

        // Rendered always, revealed by CSS when anything in this group is ticked (:has). Ticking
        // a design has to *settle* the demand visibly, or the alternatives keep inviting a
        // second tick for a job that is already answered.
        span("plan-farm-scale__chosen") { +"Chosen. This demand is settled." }

        div("plan-farm-scale__list") {
            recommended.produces.forEach { covered ->
                farmScaleDemandLine(
                    worldId,
                    projectId,
                    covered.itemId,
                    covered.itemName,
                    covered.quantity,
                    rateLabel = covered.hoursToCover?.let { hoursOfRunning(it) },
                    // Dismissible like any other line: "I am buying this from a villager" is an
                    // answer to a demand that happens to have a design, too. Dismissing the last
                    // line a design covers takes the design with it, which is the point.
                    canDismiss = isWorldAdmin,
                )
            }
        }

        if (recommended.alsoRemoves.isNotEmpty()) {
            p("plan-farm-scale__knock-on") {
                +"Also removes "
                +recommended.alsoRemoves.joinToString(", ") {
                    "${"%,d".format(Locale.ROOT, it.quantity)} ${it.itemName}"
                }
                +": work that only exists to feed the above."
            }
        }

        if (choice.alternatives.isNotEmpty()) {
            // Same fold shape as "Needs attention" (MCO-400) and the folded resource tail
            // (MCO-478): a `details` whose summary is a ghost button that says what it will do.
            details("plan-farm-scale__alternatives") {
                summary {
                    span(buttonClasses(ButtonVariant.GHOST, small = true, classes = "plan-farm-scale__alternatives-toggle")) {
                        span("plan-farm-scale__alternatives-toggle--closed") {
                            +"${choice.alternatives.size} other ${designWord(choice.alternatives.size)} ${coverVerb(choice.alternatives.size)} this ▾"
                        }
                        span("plan-farm-scale__alternatives-toggle--open") {
                            +"Hide the other ${designWord(choice.alternatives.size)} ▴"
                        }
                    }
                }
                div("plan-farm-scale__alternative-list") {
                    choice.alternatives.forEach { alternative -> alternativeDesign(alternative, selectable = isWorldAdmin) }
                }
            }
        }
    }
}

/**
 * One alternative inside a choice: the name, its own coverage time, and the link.
 *
 * It does **not** reprint the quantities. They are identical to the recommendation's by
 * construction — that is what put these designs in one group — and printing them again is the
 * duplication MCO-483 is removing, one level further in.
 */
private fun FlowContent.alternativeDesign(suggestion: FarmSuggestion, selectable: Boolean) {
    div("plan-farm-scale__alternative") {
        designSelect(suggestion, selectable)
        suggestion.coverageHours?.let { hours ->
            span("plan-farm-scale__rate") { +hoursOfRunning(hours) }
        }
        a(classes = "plan-farm-scale__design-link") {
            href = Link.Ideas.single(suggestion.ideaId)
            title = "Open ${suggestion.ideaName}"
            +"View design"
        }
    }
}

/**
 * The checkbox and the name, as one target.
 *
 * The checkbox replaced the per-row "Import into this world" link rather than sitting beside it
 * (MCO-459). Two doors to the same place on an already dense row is a choice nobody wants to
 * make; selecting a design and submitting is the old flow exactly, one click longer, and every
 * other route into the review screen still exists from the idea page itself.
 *
 * Still a checkbox and not a radio, though a choice is one-of-N: the batch form carries every
 * choice on the page, and one radio group per choice would need a field name per group — a wire
 * format change to [SELECTED_DESIGN_FIELD] for a rule the same form can hold with a data
 * attribute. Exclusivity within a group is enforced in `farm-suggestions.js`, and the fold means
 * the second tick is not even reachable without opening it.
 */
/** The design's name, with the box that puts it in the batch for someone who may import it (MCO-626). */
private fun FlowContent.designSelect(suggestion: FarmSuggestion, selectable: Boolean) {
    if (!selectable) {
        span("plan-farm-scale__design-name") { +suggestion.ideaName }
        return
    }
    label("plan-farm-scale__select") {
        htmlFor = "design-select-${suggestion.ideaId}"
        checkBoxInput(classes = "plan-farm-scale__select-box") {
            id = "design-select-${suggestion.ideaId}"
            name = SELECTED_DESIGN_FIELD
            value = suggestion.ideaId.toString()
        }
        span("plan-farm-scale__design-name") { +suggestion.ideaName }
    }
}

/**
 * What ranked the designs in this choice, as a sentence — null when there is nothing to explain.
 *
 * Every branch names the evidence rather than asserting a winner: the runner-up's time is printed
 * beside the leader's precisely because 5.7h against 5.8h is a coin toss and should read as one.
 */
private fun recommendationNote(choice: FarmSuggestionChoice): String? {
    val total = choice.designs.size
    return when (val reason = choice.reason) {
        is RecommendationReason.Sole -> null
        is RecommendationReason.Fastest -> {
            val mine = runningTime(reason.hours)
            val next = runningTime(reason.runnerUpHours)
            // The ice farms differ by 1.4%, which at this precision is no difference at all:
            // "~17 min against ~17 min for the next" states a gap the reader cannot see and
            // reads as a bug. Say that it is a hair rather than printing the same figure twice.
            if (mine == next) "Fastest of $total designs that cover this, though only just: both cover it in about $mine."
            else "Fastest of $total designs that cover this: $mine against $next for the next."
        }
        is RecommendationReason.OnlyMeasured ->
            "The only one of $total designs here with a measured rate: ${runningTime(reason.hours)}."
        is RecommendationReason.NoFasterOption -> when (val hours = reason.hours) {
            null -> "$total designs cover this, none with a measured rate. Listed by name."
            else -> "$total designs cover this in the same ${runningTime(hours)}. Listed by name."
        }
    }
}

private fun designWord(count: Int): String = if (count == 1) "design" else "designs"

private fun coverVerb(count: Int): String = if (count == 1) "covers" else "cover"

/**
 * How long the farm has to run, in the unit a player would say it in.
 *
 * Sub-hour figures are the common case and "0.1 hours" is not how anyone thinks about ten
 * minutes; past a day, minutes and hours both stop being the point.
 */
private fun hoursOfRunning(hours: Double): String = "${runningTime(hours)} running"

/**
 * The same figure without the "running" suffix, for the sentence that compares two of them
 * (MCO-483) — "~5.7 h against ~5.8 h running for the next" reads as one farm, not two.
 */
internal fun runningTime(hours: Double): String = when {
    hours < 1.0 -> "~${kotlin.math.max(1, kotlin.math.round(hours * 60).toInt())} min"
    hours < 24.0 -> "~%.1f h".format(Locale.ROOT, hours)
    else -> "~%.1f days".format(Locale.ROOT, hours / 24)
}

/**
 * The partial-dependency notice (MCO-299): items this plan still gathers by hand that a
 * farm project in the world has promised but is not producing yet.
 *
 * Bottom of the plan, deliberately low visual weight — it changes nothing about what to do
 * today, it only says the manual work is a stopgap. It appears solely for farms that are
 * *not* operational; once one is Done, its items move into "Collect" and the
 * line for them disappears on its own.
 */
/**
 * The farms this project waits on (MCO-299, reframed by MCO-461).
 *
 * This shipped as a promise — "63,213 Redstone Dust will come from Witch Hut Farm once it is
 * running". Every word true, but it read as a courtesy note rather than an ordering fact, so
 * nothing on the page contradicted the suggestion list offering to import that same farm again.
 *
 * It now leads with the relationship — *Prerequisite* — and keeps the promise as the
 * explanation underneath it. Same farm, same numbers, one claim instead of two: the list comes
 * from [prerequisiteFarmsFor], which reads the roadmap's own edges, so this page and the
 * roadmap cannot disagree about what blocks what.
 */
private fun FlowContent.pendingFarmNotice(worldId: Int, pendingFarms: List<PendingFarmSupply>) {
    if (pendingFarms.isEmpty()) return

    div("plan-pending-farms") {
        id = "plan-pending-farms"
        sectionHeading("Prerequisites")
        pendingFarms.forEach { farm ->
            p("plan-pending-farms__line") {
                a(classes = "plan-pending-farms__project") {
                    href = "/worlds/$worldId/projects/${farm.projectId}"
                    +farm.projectName
                }
                +" comes first. It makes "
                +itemsPhrase(farm.items)
                +" this build needs. Gather "
                +(if (farm.items.size == 1) "it" else "them")
                +" by hand until it is running."
            }
        }
    }
}

/** "32 Iron Ingot", "32 Iron Ingot and 12 Gold Ingot", "32 Iron Ingot, 12 Gold Ingot and 4 Diamond". */
private fun itemsPhrase(items: List<PendingFarmItem>): String {
    // Separated, like every other quantity on this page. Unformatted was survivable while
    // this read "32 Iron Ingot"; MCO-461 made it a prerequisite line carrying farm-scale
    // numbers, and "2400" beside the roll-up's "2,400" reads as a different number.
    val parts = items.map { "%,d %s".format(Locale.ROOT, it.quantity, it.itemName) }
    return when (parts.size) {
        1 -> parts.first()
        2 -> "${parts[0]} and ${parts[1]}"
        else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }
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


/** Renders the "Feeds 24 Birch Door · 40 Chest" reverse-provenance line, when present. */
internal fun FlowContent.feedsLine(label: FeedsLabel?) {
    if (label == null) return
    div("resource-row__feeds") {
        label.title?.let { attributes["title"] = it }
        +label.text
    }
}


/**
 * "Needs attention", ordered and collapsed (MCO-400).
 *
 * The section used to render every unresolved question as an equal amber callout in id order.
 * On the YAMS import that is 25 stacked warnings opening with "Charcoal or Coal" (2 items) and
 * burying "Planks" (110,824 items — 96% of all the material behind these questions) at
 * position 19. The count was never the real problem: the questions are already one per tag, not
 * one per consumer. The problem is that a two-item decision and a hundred-thousand-item decision
 * look exactly alike, in an order that has nothing to do with either.
 *
 * So: blocked rows first, since they cannot be answered by picking at all and no amount of
 * variant-choosing moves them; then the questions by how much material each decides, with the
 * tail folded away.
 */
private fun FlowContent.needsAttentionList(
    project: Project,
    activities: List<Activity>,
    versionGaps: Set<String> = emptySet(),
) {
    val blocked = activities.filter { it.status == PlanNodeStatus.BLOCKED }
    val questions = attentionQuestions(activities)

    div("resource-list") {
        blocked.forEach { blockedActivityRow(project.worldId, project.id, it, it.item.id in versionGaps) }
    }

    if (questions.isEmpty()) return

    val leadCount = leadingQuestionCount(questions)
    val lead = questions.take(leadCount)
    val rest = questions.drop(leadCount)

    div("plan-attention") {
        id = "plan-attention"
        p("plan-attention__lead") { +attentionLead(questions, leadCount) }
        div("resource-list") {
            lead.forEachIndexed { i, question -> openTagActivityRow(project.worldId, project.id, question, open = i == 0) }
        }
        if (rest.isNotEmpty()) {
            // MCO-507: "answer the remaining N with the recommended pick", loaded on demand.
            //
            // Lazy rather than rendered inline because the picks need the item-source graph to
            // rank, and the ranking that this control *shows* must be the same computation that
            // the POST then *applies* — a preview built here from a threaded-in graph would be a
            // second implementation of "recommended", free to drift from the one that writes.
            // One request, on a section that only exists when there is a tail to fold.
            //
            // Empty response when there is nothing to offer (fewer than two folded questions, or
            // no graph), so the placeholder is replaced by nothing.
            loadOnArrival("/worlds/${project.worldId}/projects/${project.id}/plan/attention/bulk")
            details("plan-attention__rest") {
                summary {
                    span(buttonClasses(ButtonVariant.GHOST, small = true, classes = "plan-attention__toggle")) {
                        span("plan-attention__toggle--closed") { +"Show ${rest.size} smaller choices ▾" }
                        span("plan-attention__toggle--open") { +"Hide smaller choices ▴" }
                    }
                }
                div("resource-list") {
                    rest.forEach { openTagActivityRow(project.worldId, project.id, it) }
                }
            }
        }
    }
}

/**
 * The questions "Needs attention" folds away — the small tail, and the exact set MCO-507's bulk
 * action is allowed to answer.
 *
 * Exposed because the action must cover precisely what the section hid and nothing else: offering
 * to answer a *lead* question would be offering to answer the ones worth reading. One definition,
 * read by the renderer below and by `PlanAttentionBulkPipeline` on the server.
 */
/**
 * The questions the planner answered for you (MCO-410), listed rather than hidden.
 *
 * An auto-resolved choice is still a decision, and a plan that quietly contains decisions with no
 * author is worse than one that asks too much — MCO-410's own argument is that *a wrong visible
 * answer gets corrected and a wrong invisible one does not*. So each is shown with the share of
 * the plan that justified not asking, and links to the same drill picker an unanswered question
 * would have. Overriding one writes an ordinary override, which then beats the assumption on
 * every later derivation.
 *
 * Rendered after the activity groups rather than inside Needs attention, which is where it was
 * first put: that section only exists while questions remain, so the disclosure disappeared in
 * the exact case it is for — every remaining question answered for you.
 */
private fun FlowContent.assumedChoices(project: Project, assumptions: List<TagAssumption>) {
    if (assumptions.isEmpty()) return

    div("assumed-choices") {
        span("assumed-choices__label") {
            +("Answered for you: ${assumptions.size} " +
                (if (assumptions.size == 1) "choice" else "choices") + " too small to ask about")
        }
        ul("assumed-choices__list") {
            for (assumption in assumptions) {
                li("assumed-choices__item") {
                    // Opens the drill the same way ⇄ does (MCO-699): on the member the tag was
                    // answered with, whose Active choices row is where the answer is changed. The
                    // href is the same drill as a full page, for a new tab or a reload.
                    val encodedTagId = URLEncoder.encode(assumption.tagId, StandardCharsets.UTF_8)
                    val pushUrl = "/worlds/${project.worldId}/projects/${project.id}?drill=$encodedTagId"
                    a(href = pushUrl, classes = "assumed-choices__link") {
                        attributes["hx-get"] = "/worlds/${project.worldId}/projects/${project.id}/plan/chain/$encodedTagId"
                        attributes["hx-target"] = "#project-content"
                        attributes["hx-swap"] = "outerHTML"
                        attributes["hx-push-url"] = pushUrl
                        attributes["data-drill-nav"] = "in"
                        +assumption.tagName
                    }
                    span("assumed-choices__answer") { +" → ${assumption.memberName}" }
                    span("assumed-choices__share") {
                        +" (${shareLabel(assumption.shareOfPlan)} of the plan)"
                    }
                }
            }
        }
    }
}

/** A share this small reads as "0.0%" at one decimal, which says nothing. */
private fun shareLabel(share: Double): String {
    val pct = share * 100
    return when {
        pct >= 1 -> "%.0f%%".format(Locale.ROOT, pct)
        pct >= 0.01 -> "%.2f%%".format(Locale.ROOT, pct)
        else -> "under 0.01%"
    }
}

internal fun foldedAttentionQuestions(activities: List<Activity>): List<Activity> {
    val questions = attentionQuestions(activities)
    if (questions.isEmpty()) return emptyList()
    return questions.drop(leadingQuestionCount(questions))
}

/** The open questions in the order the section asks them: biggest decision first. */
private fun attentionQuestions(activities: List<Activity>): List<Activity> =
    activities
        .filter { it.status == PlanNodeStatus.OPEN_TAG }
        .sortedWith(compareByDescending<Activity> { it.quantity }.thenBy { it.item.name })

/**
 * How many questions to show before folding the rest away.
 *
 * Enough to cover [ATTENTION_COVERAGE] of the material the questions decide, capped at
 * [MAX_LEADING_QUESTIONS] — coverage alone would expand nearly everything when demand happens to
 * be spread evenly, which is the wall again. Always at least one: a section whose every question
 * is hidden behind a toggle reads as an empty section.
 *
 * A remainder of one or two is not worth a fold, so those stay open.
 */
private fun leadingQuestionCount(questionsByQuantityDesc: List<Activity>): Int {
    val total = questionsByQuantityDesc.sumOf { it.quantity }
    if (total <= 0) return questionsByQuantityDesc.size.coerceAtMost(MAX_LEADING_QUESTIONS)

    var covered = 0L
    var count = 0
    for (activity in questionsByQuantityDesc) {
        covered += activity.quantity
        count++
        if (count >= MAX_LEADING_QUESTIONS) break
        if (covered.toDouble() / total >= ATTENTION_COVERAGE) break
    }
    return if (questionsByQuantityDesc.size - count < MIN_FOLDED) questionsByQuantityDesc.size else count
}

/**
 * The line above the questions: "25 questions to answer — the first decides 96% of the material
 * behind them."
 *
 * The percentage is the point: it is what tells you that answering the top question is most of
 * the work, and that the twenty below it are detail. Stated only when something is actually
 * folded away, and only when the quantities can support the claim.
 *
 * It also carries the "provisional" warning that used to live in the Next up widget (MCO-482, moved
 * by MCO-504). Next up is now suppressed entirely while a question is open, so this is the only
 * place that can say why the plan below is not yet final — and it is the right place, because it
 * is where the questions are.
 */
private fun attentionLead(questions: List<Activity>, leadCount: Int): String {
    val noun = if (questions.size == 1) "question" else "questions"
    val provisional = if (questions.size == 1) {
        "The plan below is provisional until it is answered."
    } else {
        "The plan below is provisional until they are answered."
    }

    if (leadCount >= questions.size) {
        return "${questions.size} $noun to answer. $provisional"
    }

    val total = questions.sumOf { it.quantity }
    if (total <= 0) return "${questions.size} $noun to answer, largest first. $provisional"

    val covered = questions.take(leadCount).sumOf { it.quantity }
    val percent = (covered * 100.0 / total).roundToInt()
    val these = if (leadCount == 1) "the first decides" else "these $leadCount decide"
    return "${questions.size} $noun to answer. ${these.replaceFirstChar { it.uppercase() }} $percent% of the material behind them. " +
        provisional
}

/** Show questions until they cover this share of the material the whole section decides. */
private const val ATTENTION_COVERAGE = 0.9

/** Never lead with more than this many, however flat the distribution. */
private const val MAX_LEADING_QUESTIONS = 5

/** A remainder smaller than this is not worth hiding behind a toggle. */
private const val MIN_FOLDED = 3

/**
 * OPEN_TAG row: amber callout, indicates variant pick needed.
 *
 * [open] loads the picker with the page instead of behind Choose. The caller passes it for the
 * top question only (MCO-504): that is the one deciding the most material, so having its options
 * already showing is what says "this is what to do now" — the job Next up did for questions
 * before it was withdrawn from them. Lazy, like the bulk slot, so the options are ranked by the
 * endpoint that applies the pick rather than by a second copy of the ranking here.
 */
private fun FlowContent.openTagActivityRow(worldId: Int, projectId: Int, activity: Activity, open: Boolean = false) {
    val encodedItemId = URLEncoder.encode(activity.item.id, StandardCharsets.UTF_8)
    val pickerSlotId = "picker-${activity.item.id.replace(Regex("[^a-zA-Z0-9]"), "-")}"
    val pickerUrl =
        "/worlds/$worldId/projects/$projectId/plan/chain/$encodedItemId/sources?node=$encodedItemId&origin=list"
    div("callout") {
        id = "plan-activity-${activity.item.id.replace(":", "-")}"
        div("callout__body") {
            // The quantity leads (MCO-400). Without it every question looks alike, and on a real
            // import they are not: on the YAMS build one choice carries 110,824 items and the
            // next-but-three carries 2. Same words, four orders of magnitude apart.
            div("plan-attention__line") {
                span("plan-attention__quantity") { +"%,d".format(Locale.ROOT, activity.quantity) }
                +" "
                itemName(activity.item.id, activity.item.name)
            }
            // And then the question itself (MCO-504). MCO-489 made the label name the options
            // — "Red Sand or Sand" rather than "Smelts To Glass" — but the row still never said
            // what picking one *does*, and ended in "(open tag)", which is a PlanNodeStatus enum
            // name that had leaked from the engine onto the page.
            div("plan-attention__question") { +VARIANT_QUESTION }
        }
        // Resolve inline: drops the tag-member picker below this row; a pick re-renders the
        // List lens (origin=list) so the resolved tag leaves "Needs attention", and the
        // question that is now on top opens in its place.
        // Secondary, not primary: the open question above is the one to act on, and a solid
        // lapis button on the row below it would pull the eye away from it.
        if (!open) {
            secondaryButton(small = true) {
                type = ButtonType.button
                attributes["hx-get"] = pickerUrl
                attributes["hx-target"] = "#$pickerSlotId"
                attributes["hx-swap"] = "innerHTML"
                +"Choose"
            }
        }
        // ⇄ still opens the full drill to explore/re-pin the whole chain.
        drillButton(worldId, projectId, encodedItemId)
    }
    div("chain-node__picker") {
        id = pickerSlotId
        if (open) loadOnArrival(pickerUrl)
    }
}

/**
 * BLOCKED row: warning callout.
 *
 * [missingFromVersion] separates the two reasons a row blocks, which want different actions of the
 * reader. "No feasible source" is a fact about this Minecraft version — a command block is not
 * obtainable and no amount of editing changes that. An id the version's catalog does not contain
 * at all is a fact about *the row*: it survived a version switch that removed the item, and the fix
 * is to swap it for whatever replaced it. Saying "no feasible source found" for the second case
 * sends the reader looking for a recipe that was never the problem.
 */
private fun FlowContent.blockedActivityRow(
    worldId: Int,
    projectId: Int,
    activity: Activity,
    missingFromVersion: Boolean = false,
) {
    val encodedItemId = URLEncoder.encode(activity.item.id, StandardCharsets.UTF_8)
    div("callout") {
        id = "plan-activity-${activity.item.id.replace(":", "-")}"
        div("callout__body") {
            span("callout__lead") { +"Blocked:" }
            +" "
            itemName(activity.item.id, activity.item.name)
            if (missingFromVersion) {
                +" is not in this world's Minecraft version"
            } else {
                +" has no source Seam can find"
            }
        }
        drillButton(worldId, projectId, encodedItemId)
    }
}

/**
 * The ⇄ drill button that navigates to the chain drill view for an activity's item.
 * [encodedItemId] must be URL-encoded (e.g. `%23minecraft:planks` for tag ids with `#`).
 */
private fun FlowContent.drillButton(worldId: Int, projectId: Int, encodedItemId: String) {
    val drillUrl = "/worlds/$worldId/projects/$projectId/plan/chain/$encodedItemId"
    val pushUrl = "/worlds/$worldId/projects/$projectId?drill=$encodedItemId"
    ghostButton(small = true) {
        type = ButtonType.button
        attributes["hx-get"] = drillUrl
        attributes["hx-target"] = "#project-content"
        attributes["hx-swap"] = "outerHTML"
        attributes["hx-push-url"] = pushUrl
        attributes["aria-label"] = "View source chain"
        // Marks the drill entry point so plan-view.js can remember the page's scroll
        // position and restore it when "< Back to plan" (DrillView.kt) returns here.
        attributes["data-drill-nav"] = "in"
        +"⇄"
    }
}

internal fun groupLabel(group: ActivityGroup): String = when (group) {
    ActivityGroup.NEEDS_ATTENTION -> "Needs attention"
    // Not "from farms": a project linked as an item's source supplies it too, and lands here.
    ActivityGroup.COLLECT_SUPPLIED -> "Collect"
    ActivityGroup.GATHER -> "Gather"
    ActivityGroup.HUNT -> "Hunt"
    ActivityGroup.LOOT -> "Loot"
    ActivityGroup.TRADE -> "Trade"
    ActivityGroup.SMELT -> "Smelt"
    ActivityGroup.CRAFT -> "Craft"
    ActivityGroup.OTHER -> "Other"
}

/**
 * Modal that uploads a Litematica file and replaces the project's resource list with the
 * build's exact material counts. When the project already has resources it warns that
 * the upload replaces them, since a schematic is the complete material list for a build.
 */
fun FlowContent.resourceSchematicModal(worldId: Int, projectId: Int, existingResourceCount: Int) {
    modal(id = "resource-schematic-modal", title = "Upload schematic") {
        if (existingResourceCount > 0) {
            val noun = if (existingResourceCount == 1) "resource" else "resources"
            p("modal__warning") {
                +"This replaces the project's $existingResourceCount existing $noun."
            }
        }
        form {
            hxPost("/worlds/$worldId/projects/$projectId/resources/from-schematic")
            hxTarget("#plan-resource-table")
            hxSwap("outerHTML")
            hxIndicator("#resource-schematic-progress")
            attributes["hx-encoding"] = "multipart/form-data"
            hxOnSuccess("this.reset(); this.closest('dialog')?.close()")

            label {
                htmlFor = "resource-schematic-file"
                +"Schematic files"
                span("required-indicator") { +"*" }
            }
            input(classes = "form-control") {
                id = "resource-schematic-file"
                type = InputType.file
                name = "schematicFile"
                accept = ".litematic"
                required = true
                // A build that spans dimensions is several files (MCO-414); replacing the
                // list from only one of them would drop the rest of the build.
                multiple = true
            }
            fieldError("schematicFile")

            // Upload/parse feedback: hidden until the request is in flight (see
            // .htmx-indicator in modal.css) — large schematics can take a while to
            // parse and there's otherwise no visible sign of progress.
            div("modal__progress htmx-indicator") {
                id = "resource-schematic-progress"
                div("modal__progress-spinner") {}
                span { +"Parsing schematic…" }
            }

            modalActions {
                primaryButton {
                    type = ButtonType.submit
                    +"Replace resources"
                }
                ghostButton {
                    type = ButtonType.button
                    attributes["onclick"] = "this.closest('dialog')?.close()"
                    +"Cancel"
                }
            }
        }
    }
}

/** Fragment for detail-content endpoint response (inner content of #project-content). */
fun gatheringPlannerFragment(
    project: Project,
    resources: List<ResourceGatheringItem>,
    tasks: List<ActionTask>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int> = emptyMap(),
    /** What tagged chests hold, by item id (MCO-539). Empty where nothing is tagged. */
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
    pendingFarms: List<PendingFarmSupply> = emptyList(),
    farmScaleThreshold: Int = World.DEFAULT_FARM_SCALE_THRESHOLD,
    farmSuggestions: List<FarmSuggestion> = emptyList(),
    /** Stored ids this world's Minecraft version has no catalog entry for (MCO-157). */
    versionGaps: Set<String> = emptySet(),
    isWorldAdmin: Boolean = false,
    /** Farm-scale demand this world has decided against (MCO-407). */
    farmDismissals: List<FarmDismissal> = emptyList(),
    /** How long each farm runs for this plan (MCO-604); empty draws Collect as one panel, as before. */
    farmRuns: List<FarmRun> = emptyList(),
    /** Whether a farm can make an item in this world's version (MCO-565). Required: a default here is how a caller would bring tuff back. */
    isRenewable: (String) -> Boolean,
    /** How far each item stacks, for counts in boxes (MCO-707). Required, like [isRenewable]. */
    stackSizes: StackSizes,
    /** Swap by id alongside another response's main target, rather than being the target. */
    outOfBand: Boolean = false,
    /** Arrange mode of the PLAN panel (MCO-736). */
    arrange: Boolean = false,
): String = createHTML().div {
    id = "project-content"
    if (outOfBand) {
        hxOutOfBands("true")
        // Survives the swap (htmx strips hx-swap-oob), so the page's scripts can tell a plan that
        // came along with another change from one that replaced the view — resource-panel.js
        // keeps the panel open for the first. Read off the element, not htmx's event detail.
        attributes["data-out-of-band"] = "true"
    }
    gatheringPlannerContent(
        project, resources, tasks, plan, progressMap, measurements, pendingFarms, farmScaleThreshold, farmSuggestions,
        versionGaps, isWorldAdmin, farmDismissals, farmRuns, isRenewable, stackSizes, arrange,
    )
}

/** OOB fragment to update #project-progress after task create/complete. */
fun taskProgressOobFragment(completed: Int, total: Int): String =
    createHTML().div {
        id = "project-progress"
        attributes["hx-swap-oob"] = "innerHTML:#project-progress"
        if (total > 0) {
            progressBar(completed, total)
            p("project-detail__overall-progress-label") {
                +"$completed of $total tasks completed"
            }
        }
    }
