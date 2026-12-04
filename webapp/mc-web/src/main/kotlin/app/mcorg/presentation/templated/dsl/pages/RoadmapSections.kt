package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.styledButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.domain.model.world.RoadmapCycle
import app.mcorg.domain.model.world.RoadmapCycleOption
import app.mcorg.domain.model.world.RoadmapCycleOrder
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.SPAN
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.strong

/**
 * The loops in this world, and the question only a person can answer (MCO-460).
 *
 * Two farms that each consume a farm-scale amount of the other's output is not bad data — both
 * edges are derived from real demand and both are true. What it is, is a sequencing decision:
 * which one do you build first, knowing you will hand-gather the other's input until it runs.
 *
 * The page has already broken each loop at its smallest claim so nothing below it shows two
 * projects each blocking the other. That guess is stated rather than hidden — a roadmap that
 * quietly picked an order would be a roadmap you could not trust the rest of.
 *
 * **The roadmap is still derived, never curated** — with this one exception that proves the rule.
 * What an answer records is a *subtraction* — "set this edge aside" — never an ordering someone
 * typed in. Asserting an order is `project_dependencies`, and that is MCO-302's editor.
 */
internal fun FlowContent.cycleSection(roadmap: Roadmap, canEdit: Boolean) {
    // Only an open question earns the space above the card. A loop somebody already answered is a
    // hand-made ordering like any other, and lives beside them — see [settledLoopsSection].
    if (roadmap.cycles.isEmpty()) return

    div("roadmap-cycles") {
        id = "roadmap-cycles"
        sectionHeading("Circular supply")

        roadmap.cycles.forEach { cycle -> cyclePrompt(roadmap.worldId, cycle, canEdit) }
    }
}

/**
 * The loops somebody has settled, one line each, so they can still be undone.
 *
 * They used to share the box above the card with the open questions, so a single answer kept that
 * box on every load of the page for good. An answer is an ordering, not a question: it sits with
 * the page's other hand-made orderings and costs the top of the page nothing.
 */
internal fun FlowContent.settledLoopsSection(roadmap: Roadmap, canEdit: Boolean) {
    val orders = roadmap.resolvedOrders
    if (orders.isEmpty()) return
    div("rmg-section rmg-gathering") {
        id = "roadmap-settled-loops"
        div("rmg-gathering__head") {
            sectionHeading { +"SETTLED LOOPS · ${orders.size}" }
            span("section-note") { +"farms that supply each other, in the order you chose" }
        }
        div("rmg-chips") {
            orders.forEach { order -> resolvedOrderRow(roadmap.worldId, order, canEdit) }
        }
    }
}

/**
 * One unanswered loop: what it is, what was assumed, and the alternatives.
 *
 * Answering is admin-only (the route is), so a member is told the loop and the assumption, and
 * is neither asked the question nor shown buttons that can only refuse (MCO-626).
 */
private fun FlowContent.cyclePrompt(worldId: Int, cycle: RoadmapCycle, canEdit: Boolean) {
    div("roadmap-cycles__item") {
        p("roadmap-cycles__lead") {
            +cycle.projectNames.joinToString(" and ")
            +" each supply the other."
            if (canEdit) +" Which comes first?"
        }
        p("roadmap-cycles__assumed") {
            +"Assuming "
            strong { +cycle.breaking.firstProjectName }
            +" for now. Its "
            +cycle.breaking.claimText()
            +" is the smaller claim, so it is the easier one to cover by hand."
        }
        if (canEdit) div("roadmap-cycles__options") {
            cycle.options.forEach { option ->
                form(classes = "roadmap-cycles__option") {
                    method = FormMethod.post
                    action = "/worlds/$worldId/roadmap/cycle-order"
                    hiddenInput { name = "first"; value = option.firstProjectId.toString() }
                    hiddenInput { name = "waiting"; value = option.waitingProjectId.toString() }
                    styledButton(if (option == cycle.breaking) ButtonVariant.SECONDARY else ButtonVariant.GHOST, small = true) {
                        type = ButtonType.submit
                        +"${option.firstProjectName} first"
                    }
                    span("roadmap-cycles__option-note") {
                        +"sets aside ${option.claimText()} from ${option.waitingProjectName}"
                    }
                }
            }
        }
    }
}

/** A loop somebody has already settled: which farm comes first, and the undo. */
private fun FlowContent.resolvedOrderRow(worldId: Int, order: RoadmapCycleOrder, canEdit: Boolean) {
    div("rmg-gathering__item") {
        span("rmg-chip__name") {
            +"You put "
            strong { +order.firstProjectName }
            +" before "
            strong { +order.waitingProjectName }
        }
        // The route is admin-only, like `gather instead`; a button that can only refuse is noise.
        if (canEdit) {
            form(classes = "rmg-gathering__undo") {
                method = FormMethod.post
                action = "/worlds/$worldId/roadmap/cycle-order/clear"
                hiddenInput { name = "first"; value = order.firstProjectId.toString() }
                hiddenInput { name = "waiting"; value = order.waitingProjectId.toString() }
                ghostButton(small = true) {
                    type = ButtonType.submit
                    +"Undo"
                }
            }
        }
    }
}

/**
 * "2,400 Gunpowder", or "the dependency" when the edge is a declared row with no item.
 *
 * A declared `project_dependencies` edge carries no quantity by design, so this must not
 * invent one — see [RoadmapCycleOption.quantity].
 */
private fun RoadmapCycleOption.claimText(): String =
    if (quantity != null && itemName != null) "%,d %s".format(Locale.ROOT, quantity, itemName)
    else "the dependency"

/**
 * The roadmap's title and meta line, above its card as on every other page (MCO-505).
 *
 * It carried a Graph / Table switcher until MCO-529 removed the Table view: the graph page had
 * grown its own table (TO BUILD), its own 375px layout (5C) and its own answer for a world with
 * nothing built (5A), so the second view was a second place for every fix to land — and the two
 * had already drifted apart twice (MCO-318, MCO-505).
 */
internal fun FlowContent.roadmapTitle(meta: String) {
    div("roadmap-title") {
        div {
            h1("roadmap-title__name") { +"Roadmap" }
            div("roadmap-title__meta") { +meta }
        }
    }
}
