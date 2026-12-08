package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.pipeline.idea.createfragments.ReviewSection
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.idea.itemDisplayName
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.summary
import kotlinx.html.ul

/** The empty slot under a list's upload control that a several-file upload's review opens in. */
fun FlowContent.litematicReviewSlot(scope: MaterialListScope) {
    div("litematic-review-slot") { id = scope.reviewSlotId }
}

/** [litematicReviewSlot] emptied, out of band: what an accepted review leaves behind. */
fun litematicReviewSlotClearedOob(scope: MaterialListScope): String =
    createHTML().div("litematic-review-slot") {
        id = scope.reviewSlotId
        hxOutOfBands("true")
    }

/**
 * The review a several-file `.litematic` upload opens before anything reaches the list (MCO-448).
 *
 * Sections are the file's regions, as on the project import's review (MCO-398, MCO-414). Untick a
 * section, or a row inside one, and it is left out; "Add" sums the rest into the list. Nothing is
 * added until then, and the review's fields are named so a Save in the middle of it records none
 * of them (see [MaterialListScope.reviewSectionField]).
 *
 * Sent out of band into the list's [litematicReviewSlot], since the upload's own target is the
 * list. Deliberately not a nested `<form>`: the form-in-form trap `draftItemRequirementFields`
 * describes applies here too, so "Add" posts the review and the list by `hx-include`.
 *
 * All the logic is server-side — which rows count is decided by `acceptedReviewItems` from what
 * the checkboxes post — so the markup can be restyled without moving any of it. The only script
 * is the live count on the button.
 */
fun litematicReviewOob(
    scope: MaterialListScope,
    sections: List<ReviewSection>,
    fileCount: Int,
    itemNames: Map<String, String>,
    /** The way to build it the list is for, named on Add: "Add 1 section to 1 module" (board WR1). */
    wayName: String? = null,
): String = createHTML().div("litematic-review-slot") {
    id = scope.reviewSlotId
    hxOutOfBands("true")
    div("litematic-review") {
        attributes["onchange"] = REVIEW_COUNT_SCRIPT
        p("litematic-review__lead") {
            +"${sections.size} ${plural(sections.size, "section", "sections")} from $fileCount files. "
            +"Untick what you won't build. An item in two sections is added up."
        }
        sections.forEachIndexed { index, section -> reviewSection(scope, index, section, itemNames) }
        div("litematic-review__actions") {
            primaryButton {
                type = ButtonType.button
                hxPost(scope.acceptUrl)
                hxInclude("#${scope.reviewSlotId}, #${scope.listId}")
                hxTarget("#${scope.listId}")
                hxSwap("outerHTML")
                attributes["hx-encoding"] = "multipart/form-data"
                // Two counts, so a recount keeps the way's name between them.
                +"Add "
                span("litematic-review__add-sections") { +sectionsLabel(sections.size) }
                wayName?.let { +" to $it" }
                +" · "
                span("litematic-review__add-items") { +"${count(sections.sumOf { s -> s.items.values.sumOf { it.toLong() } })} items" }
            }
            ghostButton {
                type = ButtonType.button
                attributes["onclick"] = "this.closest('.litematic-review').remove()"
                +"Cancel"
            }
        }
    }
}

private fun FlowContent.reviewSection(
    scope: MaterialListScope,
    index: Int,
    section: ReviewSection,
    itemNames: Map<String, String>,
) {
    val total = section.items.values.sumOf { it.toLong() }
    details("litematic-review__section") {
        summary("litematic-review__section-summary") {
            input(type = InputType.checkBox, classes = "litematic-review__section-include") {
                name = scope.reviewSectionField
                value = index.toString()
                checked = true
                attributes["aria-label"] = "Include everything in ${section.name}"
            }
            span("litematic-review__section-name") { +section.name }
            span("litematic-review__section-meta") {
                +"${section.items.size} ${plural(section.items.size, "material", "materials")} · ${count(total)} items"
            }
            // Worded, as on the project review: a bare chevron next to a checkbox reads as decoration.
            span(buttonClasses(ButtonVariant.GHOST, small = true, classes = "litematic-review__toggle")) {
                span("litematic-review__toggle--closed") { +"Show materials ▾" }
                span("litematic-review__toggle--open") { +"Hide materials ▴" }
            }
        }
        ul("litematic-review__rows") {
            section.items.entries.sortedByDescending { it.value }.forEach { (itemId, amount) ->
                li("litematic-review__row") {
                    val inputId = "${scope.reviewSlotId}-$index-$itemId"
                    input(type = InputType.checkBox, classes = "litematic-review__row-include") {
                        id = inputId
                        name = scope.reviewRowField(index, itemId)
                        value = amount.toString()
                        checked = true
                    }
                    label {
                        htmlFor = inputId
                        +"${itemDisplayName(itemId, itemNames[itemId])} × ${count(amount.toLong())}"
                    }
                }
            }
        }
    }
}

private fun sectionsLabel(sections: Int) = "$sections ${plural(sections, "section", "sections")}"

private fun plural(n: Int, one: String, many: String) = if (n == 1) one else many

private fun count(n: Long) = "%,d".format(Locale.ROOT, n)

/**
 * Keeps "Add 2 sections · 2,778 items" (or "Add 2 sections to 1 module · …") true as boxes are ticked. A section counts when it is
 * ticked and has a ticked row left, which is the same rule `acceptedReviewItems` applies.
 */
private val REVIEW_COUNT_SCRIPT = """
    var sections = 0, items = 0;
    this.querySelectorAll('.litematic-review__section').forEach(function (s) {
        if (!s.querySelector('.litematic-review__section-include').checked) return;
        var rows = s.querySelectorAll('.litematic-review__row-include:checked');
        if (!rows.length) return;
        sections++;
        rows.forEach(function (r) { items += parseInt(r.value, 10) || 0; });
    });
    this.querySelector('.litematic-review__add-sections').textContent = sections + (sections === 1 ? ' section' : ' sections');
    this.querySelector('.litematic-review__add-items').textContent = items.toLocaleString('en-US') + ' items';
""".trimIndent()
