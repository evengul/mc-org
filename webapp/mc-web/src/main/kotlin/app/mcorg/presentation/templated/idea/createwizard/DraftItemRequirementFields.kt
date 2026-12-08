package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.idea.itemDisplayName
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.DIV
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.ul
import app.mcorg.pipeline.idea.schematics.DesignFormFile


/**
 * Materials, always visible (boards F1, F2): drop .litematic files, or add rows by hand.
 *
 * The drop zone is the file input itself, stretched over the zone and transparent, so a dropped
 * file lands in it natively and fires the same change a picked one does — no drag-and-drop script.
 * Once there are rows it shrinks to "Add another file", and the list folds behind the summary's
 * "Show materials"; both by CSS on whether the list has rows, so they follow a client-side add or
 * remove without a round trip.
 *
 * [itemNames] is the catalog's name for each id the form holds (MCO-445). [summary] is the summary
 * as of this render; it is re-rendered by the server whenever the list changes.
 */
fun FlowContent.draftItemRequirementFields(
    data: DesignFormData,
    itemNames: Map<String, String>,
    summary: MaterialsSummary,
    /** The .litematic files the form lists, for the summary's "From …" line. */
    files: List<DesignFormFile> = emptyList(),
) {
    val versionRange = data.versionRange ?: MinecraftVersionRange.Unbounded
    val rows = data.itemRequirements.orEmpty()

    div("form-group design-materials") {
        id = DESIGN_MATERIALS_ID
        span("form-label") { +"Materials" }

        materialsSummaryBlock(MaterialListScope(null), summary, files.filter { it.variantIndex == null }.map { it.name })

        // --- Item list ---
        draftMaterialList(MaterialListScope(null), rows, itemNames)

        // --- Litematica upload, and by hand: a column while the list is empty, a row after ---
        div("material-actions") {
        div("material-drop") {
            // Deliberately NOT a nested <form>: an inner <form> makes the HTML parser close the
            // outer one early, silently orphaning every field after it, Save included (MCO-310).
            // HTMX posts multipart straight from the input instead.
            input(type = InputType.file, classes = "material-drop__input") {
                name = "litematicFile"
                accept = ".litematic"
                attributes["aria-label"] = "Choose .litematic files"
                // A design that spans dimensions is several files (MCO-414). One file goes straight
                // into the list; several open a review by section first (MCO-448).
                multiple = true
                hxPost(MaterialListScope(null).uploadUrl)
                // The list is posted with the file and comes back whole, merged (MCO-448).
                hxInclude("#draft-item-list")
                // Emptied once sent: an unchanged selection fires no change event, so after a Cancel the
                // same files could not be picked again, and the bytes would ride along with every later post.
                attributes[CLEAR_AFTER_REQUEST] = ""
                hxTarget("#draft-item-list")
                hxSwap("outerHTML")
                hxTrigger("change")
                attributes["hx-encoding"] = "multipart/form-data"
            }
            span("material-drop__title") { +"Drop .litematic files here" }
            span("material-drop__hint") {
                +"One or several, up to 12, each under 8 MB. Seam shows you the list before adding it."
            }
            // What the zone looks like it offers; the input under it is what is clicked and focused.
            span(buttonClasses(ButtonVariant.SECONDARY, classes = "material-drop__choose")) {
                attributes["aria-hidden"] = "true"
                +"Choose files"
            }
            span(buttonClasses(ButtonVariant.SECONDARY, classes = "material-drop__again")) {
                attributes["aria-hidden"] = "true"
                +"Add another file"
            }
        }
        ghostButton(classes = "material-by-hand__open") {
            type = ButtonType.button
            attributes["aria-controls"] = "material-add-line"
            attributes["onclick"] = "openMaterialAddLine()"
            span("material-by-hand__empty") { +"Add materials by hand" }
            span("material-by-hand__more") { +"Add by hand" }
        }
        }
        fieldError("litematicFile")
        litematicReviewSlot(MaterialListScope(null))

        // Search, quantity and the action on one line: they are one gesture ("add 64 iron").
        div("item-add-line") {
            id = "material-add-line"
            attributes["hidden"] = ""
            // Ids kept because addItemScript() addresses these three fields directly; the class
            // hooks are what let the shared selectSearchedItem find them (MCO-417).
            draftItemSearchCombo(
                scope = "requirements",
                versionRange = versionRange,
                inputId = "item-search",
                selectedIdId = "selected-item-id",
                selectedLabelId = "selected-item-label",
                extraClasses = "item-add-line__search",
                labelText = "Item",
            )

            div("item-add-line__qty") {
                label { htmlFor = "item-amount"; +"Quantity" }
                input(type = InputType.number, classes = "form-control") {
                    id = "item-amount"
                    min = "1"
                    max = "2000000000"
                    value = "1"
                }
            }
            secondaryButton(classes = "item-add-line__action") {
                type = ButtonType.button
                attributes["onclick"] = addItemScript()
                +"Add"
            }
        }
    }
    // selectSearchedItem is not defined here: the productions section renders combos of its own
    // into this same <form>, and two definitions of one global mean the later render wins. It
    // lives once in draftItemSearchScript(), emitted by the form (MCO-417).
}

const val DESIGN_MATERIALS_ID = "design-materials"
const val MATERIALS_SUMMARY_ID = "draft-materials-summary"

/** What the summary says: "37 materials · 18,780 items" and the "Most:" line, or nothing yet. */
data class MaterialsSummary(val countLine: String, val mostLine: String) {
    companion object {
        val EMPTY = MaterialsSummary("", "")
    }
}

/**
 * The summary over a list. Re-rendered by `POST /designs/create/materials-summary` with the
 * list's rows whenever the list changes (`materials-changed`, fired by the form's script), so the
 * counts and the "Most:" stacks are always the server's, in the one format the design page uses.
 *
 * [fileNames] are the files dropped on this list: "From cobble-4-modules.litematic." (board WA3).
 */
fun FlowContent.materialsSummaryBlock(scope: MaterialListScope, summary: MaterialsSummary, fileNames: List<String>) {
    div("materials-summary") {
        materialsSummaryContent(scope, summary, fileNames)
    }
}

fun materialsSummaryHtml(scope: MaterialListScope, summary: MaterialsSummary, fileNames: List<String>): String =
    createHTML().div("materials-summary") { materialsSummaryContent(scope, summary, fileNames) }

private fun DIV.materialsSummaryContent(scope: MaterialListScope, summary: MaterialsSummary, fileNames: List<String>) {
    id = scope.summaryId
    hxPost(scope.summaryUrl)
    hxTrigger("materials-changed")
    // The files ride along for the "From" line: which list each was dropped on is in its fields.
    hxInclude("#${scope.listId}, #$DESIGN_FILES_LIST_ID")
    // Its own target: without one it inherits the form's #idea-form and replaces the whole form.
    hxTarget("this")
    hxSwap("outerHTML")
    if (summary.countLine.isEmpty()) return
    div("materials-summary__head") {
        span("materials-summary__count") { +summary.countLine }
        ghostButton(classes = "materials-summary__toggle") {
            type = ButtonType.button
            attributes["aria-controls"] = scope.listId
            if (scope.modeIndex == null) attributes["onclick"] = "toggleMaterialList(this)"
            else attributes["data-way-materials-toggle"] = ""
            +"Show materials"
        }
    }
    span("materials-summary__most") { +listOfNotNull(fromLine(fileNames), summary.mostLine.ifEmpty { null }).joinToString(" ") }
}

/** "From a.litematic." or "From a.litematic and b.litematic.", or null with no file (board WA3). */
internal fun fromLine(fileNames: List<String>): String? = when (fileNames.size) {
    0 -> null
    1 -> "From ${fileNames.single()}."
    else -> "From ${fileNames.dropLast(1).joinToString(", ")} and ${fileNames.last()}."
}

/**
 * On a file input that posts by htmx: emptied once its request answers, whatever the answer
 * (design-ways.js). An unchanged selection fires no change event, so after a Cancel the same files
 * could not be picked again, and the bytes would ride along with every later post.
 */
const val CLEAR_AFTER_REQUEST = "data-clear-after-request"

/** The form's own materials script: the summary refresh, Show materials, and Add by hand. */
fun materialsScript() = """
    function materialsChanged() {
        var summary = document.getElementById('$MATERIALS_SUMMARY_ID');
        if (summary && window.htmx) htmx.trigger(summary, 'materials-changed');
    }

    function toggleMaterialList(button) {
        var block = document.getElementById('$DESIGN_MATERIALS_ID');
        var open = block.classList.toggle('design-materials--open');
        button.setAttribute('aria-expanded', open ? 'true' : 'false');
        button.textContent = open ? 'Hide materials' : 'Show materials';
    }

    function openMaterialAddLine() {
        var line = document.getElementById('material-add-line');
        line.hidden = false;
        document.getElementById('$DESIGN_MATERIALS_ID').classList.add('design-materials--open');
        document.getElementById('item-search').focus();
    }

    // An upload or an accepted review swaps the whole list in; htmx 4 fires after:settle on the
    // swap target.
    document.body.addEventListener('htmx:after:settle', function (event) {
        if (event.target && event.target.id === 'draft-item-list') materialsChanged();
    });

    // A row's Remove takes it out client-side; the summary follows once it is gone.
    document.addEventListener('click', function (event) {
        var button = event.target && event.target.closest && event.target.closest('button');
        if (button && button.closest('#draft-item-list')) setTimeout(materialsChanged, 0);
    });
""".trimIndent()

private fun addItemScript() = """
    var combo = document.getElementById('selected-item-id').closest('.item-search-combo');
    var itemId = selectedItemIn(combo);
    var itemLabel = selectedItemLabelIn(combo);
    var amount = parseInt(document.getElementById('item-amount').value) || 1;
    if (!itemId) return;
    var existing = document.getElementById('item-req-' + itemId);
    if (existing) existing.remove();
    var li = document.createElement('li');
    li.id = 'item-req-' + itemId;
    li.className = 'item-req';
    li.innerHTML = '<input type="hidden" name="itemRequirements[' + itemId + ']" value="' + amount + '">' +
        '<button type="button" class="${buttonClasses(ButtonVariant.GHOST, small = true)}" onclick="this.closest(\'li\').remove()">Remove</button>';
    // The name as text, ahead of the input: the same shape the server renders a saved row in.
    li.insertBefore(document.createTextNode(itemLabel + ' \u00d7 ' + amount), li.firstChild);
    document.getElementById('draft-item-list').appendChild(li);
    document.getElementById('selected-item-id').value = '';
    document.getElementById('selected-item-label').textContent = '';
    document.getElementById('item-search').value = '';
    document.getElementById('item-amount').value = '1';
    materialsChanged();
""".trimIndent()
