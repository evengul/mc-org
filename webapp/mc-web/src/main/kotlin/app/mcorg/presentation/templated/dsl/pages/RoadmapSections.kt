package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.styledButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.world.Roadmap
import app.mcorg.domain.model.world.RoadmapCycle
import app.mcorg.domain.model.world.RoadmapCycleOption
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.SPAN
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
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

/**
 * "2,400 Gunpowder", or "the dependency" when the edge is a declared row with no item.
 *
 * A declared `project_dependencies` edge carries no quantity by design, so this must not
 * invent one — see [RoadmapCycleOption.quantity].
 */
private fun RoadmapCycleOption.claimText(): String =
    if (quantity != null && itemName != null) "%,d %s".format(Locale.ROOT, quantity, itemName)
    else "the dependency"
