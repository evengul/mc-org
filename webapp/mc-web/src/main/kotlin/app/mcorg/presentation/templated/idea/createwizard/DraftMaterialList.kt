package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.idea.itemDisplayName
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.LI
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.li
import kotlinx.html.stream.createHTML
import kotlinx.html.UL
import kotlinx.html.ul

/**
 * Which material list on the design form a row belongs to: the design's own list, or a
 * build-time variant's (MCO-463), named by its positional index.
 *
 * One place for the three names a row carries — the list's DOM id, the row's DOM id and the
 * hidden field's name — because the upload handler has to read the posted list back by the same
 * names the form wrote it under (MCO-448).
 */
data class MaterialListScope(val modeIndex: String?) {
    val listId: String get() = if (modeIndex == null) "draft-item-list" else "mode-materials-$modeIndex"

    /** Where a several-file upload's review opens, under this list's upload control. */
    val reviewSlotId: String get() = "litematic-review-$listId"

    val uploadUrl: String
        get() = if (modeIndex == null) "/designs/create/litematic" else "/designs/create/litematic?mode=$modeIndex"

    /** The summary over this list, and where it is re-rendered from. */
    val summaryId: String get() = if (modeIndex == null) MATERIALS_SUMMARY_ID else "$MATERIALS_SUMMARY_ID-$modeIndex"

    val summaryUrl: String
        get() = if (modeIndex == null) "/designs/create/materials-summary" else "/designs/create/materials-summary?mode=$modeIndex"

    val acceptUrl: String
        get() = if (modeIndex == null) "/designs/create/litematic/accept" else "/designs/create/litematic/accept?mode=$modeIndex"

    // Scoped by mode: the same item appears in several variants' lists.
    fun rowId(itemId: String) = if (modeIndex == null) "item-req-$itemId" else "item-req-$modeIndex-$itemId"

    fun fieldName(itemId: String) =
        if (modeIndex == null) "itemRequirements[$itemId]" else "modeRequirements[$modeIndex][$itemId]"

    /** The item id a posted field names, or null when the field belongs to another list. */
    fun itemIdOf(fieldName: String): String? {
        val prefix = if (modeIndex == null) "itemRequirements[" else "modeRequirements[$modeIndex]["
        if (!fieldName.startsWith(prefix) || !fieldName.endsWith("]")) return null
        return fieldName.removePrefix(prefix).removeSuffix("]").takeIf { it.isNotBlank() }
    }

    /**
     * A review's checkboxes, named per list: every review on the form posts with the whole form,
     * so a variant's "Add" must not pick up the base list's open review, or the other way round.
     * None of them start with `itemRequirements[` or `modeRequirements[`, so a Save made while a
     * review is open records nothing from it.
     */
    val reviewSectionField: String get() = "reviewSection[$listId]"

    fun reviewRowField(section: Int, itemId: String) = "reviewRow[$listId][$section][$itemId]"

    /** `(section, item id)` for a review row field of this list, or null. */
    fun reviewRowOf(fieldName: String): Pair<Int, String>? {
        val prefix = "reviewRow[$listId]["
        if (!fieldName.startsWith(prefix) || !fieldName.endsWith("]")) return null
        val body = fieldName.removePrefix(prefix).removeSuffix("]")
        val section = body.substringBefore("][", missingDelimiterValue = "").toIntOrNull() ?: return null
        val itemId = body.substringAfter("][", missingDelimiterValue = "").takeIf { it.isNotBlank() } ?: return null
        return section to itemId
    }

    val classes: String
        get() = if (modeIndex == null) "wizard-item-list" else "wizard-item-list production-mode__materials-list"
}

/**
 * A whole material list, largest first.
 *
 * Rendered whole, also by the `.litematic` upload, which replaces the list rather than appending
 * to it (MCO-448). Appending gave a second upload that shared an item with the first a second
 * row with the same DOM id and the same field name, and one of the two quantities was silently
 * lost on save.
 */
fun FlowContent.draftMaterialList(scope: MaterialListScope, rows: Map<String, Int>, itemNames: Map<String, String>) {
    ul(scope.classes) {
        id = scope.listId
        draftMaterialRows(scope, rows, itemNames)
    }
}

/** [draftMaterialList] as a response fragment. */
fun draftMaterialListHtml(scope: MaterialListScope, rows: Map<String, Int>, itemNames: Map<String, String>): String =
    createHTML().ul(scope.classes) {
        id = scope.listId
        draftMaterialRows(scope, rows, itemNames)
    }

private fun UL.draftMaterialRows(scope: MaterialListScope, rows: Map<String, Int>, itemNames: Map<String, String>) {
    rows.entries
        .sortedByDescending { it.value }
        .forEach { (itemId, qty) ->
            li("item-req") {
                id = scope.rowId(itemId)
                attributes["data-item-id"] = itemId
                +"${itemDisplayName(itemId, itemNames[itemId])} × $qty"
                hiddenInput {
                    name = scope.fieldName(itemId)
                    value = qty.toString()
                }
                materialRowRemove()
            }
        }
}

/** A material row's Remove; the summary follows from `design-form.js`. */
internal fun LI.materialRowRemove() {
    ghostButton(small = true) {
        type = ButtonType.button
        attributes["data-remove-closest"] = "li"
        +"Remove"
    }
}
