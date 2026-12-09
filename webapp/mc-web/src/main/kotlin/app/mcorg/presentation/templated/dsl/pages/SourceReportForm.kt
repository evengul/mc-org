package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.pipeline.resources.SOURCE_REPORT_NOTE_MAX
import app.mcorg.pipeline.resources.SourceReportKind
import app.mcorg.pipeline.resources.SourceReportSaved
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.sectionHeading
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.textArea

/*
 * "Report a wrong source" (MCO-249): a quiet button that opens a small form in place, on the drill
 * view and in a work row's Log strip. The form asks which step and what is wrong; the server
 * writes down the plan itself, so the player never has to describe their build.
 *
 * Quiet on purpose: it is for the rare line that is wrong, not an action on every line, so it is
 * not on the collapsed rows (the ⇆ on each one leads to the drill, where it is).
 */

/** One step of a chain, as the form's step picker lists it, in the order the drill draws them. */
data class SourceReportStep(val itemId: String, val name: String)

/** The button that opens the form into the slot [slotId]. */
internal fun FlowContent.sourceReportTrigger(
    worldId: Int,
    projectId: Int,
    encodedTargetId: String,
    slotId: String,
    encodedNodeId: String? = null,
) {
    ghostButton(small = true, classes = "source-report__open") {
        type = ButtonType.button
        val nodeQuery = encodedNodeId?.let { "?node=$it" } ?: ""
        hxGet("/worlds/$worldId/projects/$projectId/plan/chain/$encodedTargetId/report$nodeQuery")
        hxTarget("#$slotId")
        hxSwap("innerHTML")
        +"Report a wrong source"
    }
}

/** Where the form opens. Empty until the button fills it. */
internal fun FlowContent.sourceReportSlot(slotId: String) {
    div("source-report-slot") { id = slotId }
}

fun sourceReportForm(
    worldId: Int,
    projectId: Int,
    targetItemId: String,
    steps: List<SourceReportStep>,
    selectedItemId: String,
): String = createHTML().form(classes = "source-report") {
    hxPost("/worlds/$worldId/projects/$projectId/plan/chain/${encodeId(targetItemId)}/report")
    hxTarget("closest .source-report-slot")
    hxSwap("innerHTML")

    sectionHeading("Report a wrong source", level = 3)
    p("source-report__lead") {
        +"Seam writes down this step as the plan has it now, with the other ways it could go. You only need to say what's wrong."
    }

    if (steps.size > 1) {
        // Each control inside its label rather than tied by id: two rows' strips can each have
        // a form open at once, and a fixed id would point both labels at the first form.
        label("source-report__field") {
            span("source-report__label") { +"Which step of the ${steps.first().name} chain" }
            select("form-control") {
                name = "node"
                steps.forEach { step ->
                    option {
                        value = step.itemId
                        selected = step.itemId == selectedItemId
                        +step.name
                    }
                }
            }
        }
    } else {
        input(type = InputType.hidden, name = "node") { value = selectedItemId }
    }

    fieldSet("source-report__kinds") {
        legend("source-report__label") { +"What's wrong" }
        SourceReportKind.entries.forEach { kind ->
            label("filter-radio-label") {
                input(type = InputType.radio, name = "kind") { value = kind.name }
                span { +kind.label }
            }
        }
        fieldError("kind")
    }

    label("source-report__field") {
        span("source-report__label") { +"Anything to add (optional)" }
        textArea(classes = "form-control source-report__note") {
            name = "note"
            rows = "3"
            attributes["maxlength"] = SOURCE_REPORT_NOTE_MAX.toString()
        }
    }
    fieldError("note")

    div("cluster source-report__actions") {
        primaryButton(small = true) {
            type = ButtonType.submit
            +"Send report"
        }
        ghostButton(small = true) {
            type = ButtonType.button
            attributes["data-remove-closest"] = ".source-report"
            +"Cancel"
        }
    }
}

/** What replaces the form once the report is saved. */
fun sourceReportSent(itemName: String, saved: SourceReportSaved): String = createHTML().p("source-report__sent") {
    attributes["role"] = "status"
    +when (saved) {
        SourceReportSaved.NEW -> "Thanks. Your report on $itemName is in, with the plan as it stands."
        SourceReportSaved.UPDATED -> "Thanks. Your earlier report on $itemName now has this one's details."
    }
}
