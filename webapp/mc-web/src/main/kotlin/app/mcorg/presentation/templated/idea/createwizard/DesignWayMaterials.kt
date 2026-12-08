package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.DesignFormProductionMode
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import app.mcorg.presentation.OnSuccess
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.buttonClasses
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.secondaryButton
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.span

/*
 * Materials once a design is built more than one way (MCO-804, board WA3): one ruled row per way to
 * build it, in the ways' order, and every .litematic in this one place. What it makes holds only
 * outputs.
 *
 * Each row is the per-way upload MCO-463 put inside the way's block, moved: the same list
 * ([MaterialListScope] by the way's index), the same upload and review, the same file partial. A
 * row with a list shows its summary and "Add another file"; one without shows a small drop zone.
 * Which, is CSS on whether the list has rows, as for the single list, so an upload needs no
 * re-render.
 *
 * The rows follow the ways in the page: a rename or Move up in What it makes renames or moves the
 * row (design-ways.js), and adding a way to build it re-renders both (`/designs/create/ways`).
 */

const val DESIGN_MATERIAL_WAYS_ID = "design-material-ways"

/** Materials as rows per way. Called by [draftItemRequirementFields]'s caller when [DesignFormData.materialsByWay]. */
fun FlowContent.designWayMaterialsField(
    data: DesignFormData,
    itemNames: Map<String, String>,
    /** Each way's summary, by its index in [DesignFormData.productionModes]. */
    summaries: Map<Int, MaterialsSummary>,
    files: List<DesignFormFile>,
) {
    val versionRange = data.versionRange ?: MinecraftVersionRange.Unbounded
    val shown = waysInOrder(data.productionModes.orEmpty())
    div("form-group design-materials design-materials--by-way") {
        id = DESIGN_MATERIALS_ID
        span("form-label") { +"Materials" }
        p("form-help-text") { +"One list for each way to build it. An import asks which one." }
        div("matways") {
            id = DESIGN_MATERIAL_WAYS_ID
            shown.forEachIndexed { position, (index, mode) ->
                if (mode.kind != IdeaModeKind.BUILD_TIME) return@forEachIndexed
                wayMaterialsRow(
                    index.toString(), mode, position,
                    summaries[index] ?: MaterialsSummary.EMPTY,
                    files.filter { it.variantIndex == index.toString() }.map { it.name },
                    itemNames, versionRange,
                )
            }
        }
    }
}

private fun FlowContent.wayMaterialsRow(
    index: String,
    mode: DesignFormProductionMode,
    position: Int,
    summary: MaterialsSummary,
    fileNames: List<String>,
    itemNames: Map<String, String>,
    versionRange: MinecraftVersionRange,
) {
    val scope = MaterialListScope(index)
    val name = mode.name.trim()
    div("matway") {
        attributes["data-mode-index"] = index
        span("matway__name") {
            if (name.isEmpty()) classes = classes + "matway__name--unset"
            +name.ifEmpty { unnamedWay(position) }
        }
        materialsSummaryBlock(scope, summary, fileNames)
        draftMaterialList(scope, mode.requirements, itemNames)

        div("material-actions") {
            div("material-drop material-drop--way") {
                // Not a nested <form>, for the reason the single list's input gives (MCO-310).
                input(type = InputType.file, classes = "material-drop__input") {
                    // Named like the single list's: the endpoint reads only the list ?mode= names.
                    this.name = "litematicFile"
                    accept = ".litematic"
                    multiple = true
                    attributes["aria-label"] = "Choose .litematic files for ${name.ifEmpty { "this way" }}"
                    hxPost(scope.uploadUrl)
                    // The way's name rides along, so a review's Add can say which way it adds to (WR1).
                    hxInclude("#${scope.listId}, [name='productionMode[$index][name]'], [name='productionMode[$index][position]']")
                    hxOnSuccess(OnSuccess.ClearValue)
                    hxTarget("#${scope.listId}")
                    hxSwap("outerHTML")
                    hxTrigger("change")
                    attributes["hx-encoding"] = "multipart/form-data"
                }
                span("material-drop__title") { +dropTitle(name) }
                span(buttonClasses(ButtonVariant.SECONDARY, small = true, classes = "material-drop__choose")) {
                    attributes["aria-hidden"] = "true"
                    +"Choose files"
                }
                span(buttonClasses(ButtonVariant.SECONDARY, small = true, classes = "material-drop__again")) {
                    attributes["aria-hidden"] = "true"
                    +"Add another file"
                }
            }
            ghostButton(small = true, classes = "material-by-hand__open") {
                type = ButtonType.button
                attributes["data-way-materials-by-hand"] = ""
                +"Add by hand"
            }
        }
        // Its own slot: an upload's message goes to the nearest slot above the input (form-errors.js).
        fieldError("litematicFile")
        litematicReviewSlot(scope)

        div("item-add-line") {
            attributes["hidden"] = ""
            draftItemSearchCombo(
                scope = "materials-$index",
                versionRange = versionRange,
                extraClasses = "item-add-line__search",
                labelText = "Item",
            )
            val amountId = "way-material-amount-$index"
            div("item-add-line__qty") {
                label { htmlFor = amountId; +"Quantity" }
                input(type = InputType.number, classes = "form-control way-material-amount") {
                    id = amountId
                    min = "1"
                    max = "2000000000"
                    value = "1"
                }
            }
            secondaryButton(classes = "item-add-line__action") {
                type = ButtonType.button
                attributes["data-way-materials-add"] = ""
                // The row design-ways.js builds carries the same Remove the server renders.
                attributes["data-remove-class"] = buttonClasses(ButtonVariant.GHOST, small = true)
                +"Add"
            }
        }
    }
}

/**
 * "Drop 1 module's .litematic files", "Drop 4 modules' …", or "this way's" while it has no name
 * (boards WA3, WA4). design-ways.js says the same.
 */
internal fun dropTitle(wayName: String) = "Drop ${wayPossessive(wayName)} .litematic files"

private fun wayPossessive(wayName: String): String {
    val name = wayName.trim()
    return when {
        name.isEmpty() -> "this way's"
        name.endsWith("s") -> "$name'"
        else -> "$name's"
    }
}
