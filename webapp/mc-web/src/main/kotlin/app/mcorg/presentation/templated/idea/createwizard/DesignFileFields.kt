package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.IdeaProductionMode
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.savedWayNames
import app.mcorg.pipeline.idea.schematics.DESIGN_FILE_PARAM
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import app.mcorg.pipeline.idea.schematics.FILES_AT_SOURCE_PARAM
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import app.mcorg.pipeline.idea.schematics.WORLD_DOWNLOAD_AT_SOURCE_PARAM
import app.mcorg.pipeline.idea.schematics.designFileNameParam
import app.mcorg.pipeline.idea.schematics.designFileVariantParam
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxPartial
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.pipeline.idea.source.DesignSources
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.classes
import kotlinx.html.div
import kotlinx.html.hiddenInput
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML

/*
 * The .litematic files a design keeps (MCO-455), under the materials they were read for.
 *
 * A dropped file is stored at once and joins this list (the upload answers with a partial that
 * appends it); Save keeps whatever the list still holds. Remove takes a file off the list client
 * side, and Save deletes it. Where they came from is the design's Source ([designSourceField]).
 *
 * The block shows once there is a file, or once the design keeps the link instead, by CSS.
 */

const val DESIGN_FILES_ID = "design-files"
const val DESIGN_FILES_LIST_ID = "design-files-list"
const val DESIGN_SOURCE_INPUT_ID = "design-source"

fun FlowContent.designFileFields(data: DesignFormData, files: List<DesignFormFile>, filesAtSource: Boolean) {
    div("form-group design-files") {
        id = DESIGN_FILES_ID
        // A design that keeps the link instead of its file still shows the choice, with no file listed.
        if (filesAtSource) classes = classes + "design-files--at-source"
        span("form-label") { +"Files kept with the design" }
        div("design-files__list") {
            id = DESIGN_FILES_LIST_ID
            files.forEach { designFileItem(it, it.variantIndexIn(data)) }
        }
        fieldError(DESIGN_FILE_PARAM)
        p("form-help-text") {
            +"Whoever can see the design can download them, with its credit and its source beside them."
        }
        label("filter-checkbox-label design-files__at-source") {
            input(type = InputType.checkBox) {
                name = FILES_AT_SOURCE_PARAM
                value = "on"
                checked = filesAtSource
            }
            span("design-files__choice-text") {
                span { +"The maker offers the file on their own page, such as a website or a Patreon" }
                span("form-help-text") {
                    +"Seam then keeps the link under Source, not the file. A file that was posted publicly, "
                    +"such as on Discord, is kept."
                }
            }
        }
    }
}

/**
 * "Source" (owner, 2026-12-08): one link to the post the design came from, such as a Discord
 * message, on every design. Under the credit, because it is the other half of "where is this from".
 * Saving never needs it; sharing one not credited "I did" does.
 */
fun FlowContent.designSourceField(sourceUrl: String?, worldDownloadAtSource: Boolean, fillUrl: String) {
    div("form-group design-source") {
        label("form-label") {
            htmlFor = DESIGN_SOURCE_INPUT_ID
            +"Source"
        }
        // Text, not url: a url field holding a half-typed link would block Save with the browser's
        // message instead of ours.
        input(type = InputType.text, classes = "form-control") {
            id = DESIGN_SOURCE_INPUT_ID
            name = SOURCE_PARAM
            attributes["inputmode"] = "url"
            placeholder = "https://discord.com/channels/…"
            value = sourceUrl.orEmpty()
            maxLength = "2000"
            // A link to a library's design page fills the form from it (MCO-845); any other link
            // gets a 204, which leaves the form alone.
            hxPost(fillUrl)
            hxTrigger("change")
            hxInclude("closest form")
            hxTarget("#$DESIGN_FORM_ID")
            hxSwap("outerHTML")
        }
        p("form-help-text") {
            +"The post it came from, such as a Discord message. Videos and docs go under References. "
            +"Sharing needs it unless you made it. A link to a design on ${DesignSources.all.joinToString(" or ") { it.name }} fills in the rest from there."
        }
        fieldError(SOURCE_PARAM)
        // MCO-838: Seam never hosts a world download, only says the post has one.
        label("filter-checkbox-label design-source__world") {
            input(type = InputType.checkBox) {
                name = WORLD_DOWNLOAD_AT_SOURCE_PARAM
                value = "on"
                checked = worldDownloadAtSource
            }
            span { +"There's a world download at the source" }
        }
    }
}

/**
 * One listed file. Its hidden fields are what Save reads: the id, the name it downloads as, and
 * the variant it was dropped for, as that variant's position in this form.
 */
fun FlowContent.designFileItem(file: DesignFormFile, variantIndex: String?) {
    div("design-file") {
        id = "design-file-${file.fileId}"
        hiddenInput(name = DESIGN_FILE_PARAM) { value = file.fileId.toString() }
        hiddenInput(name = designFileNameParam(file.fileId)) { value = file.name }
        variantIndex?.let { hiddenInput(name = designFileVariantParam(file.fileId)) { value = it } }
        span("design-file__name") { +file.name }
        file.variant?.let { span("design-file__note") { +it } }
        if (file.hidden) span("design-file__note") { +"Reported, hidden until it is reviewed" }
        ghostButton(small = true, classes = "design-file__remove") {
            type = ButtonType.button
            attributes["data-remove-closest"] = ".design-file"
            attributes["aria-label"] = "Remove ${file.name}"
            +"Remove"
        }
    }
}

/**
 * The files an upload just stored, appended to the list. [modeIndex] is the build-time variant
 * block they were dropped on, null for the base list.
 */
fun designFilesAddedPartial(files: List<DesignFormFile>, modeIndex: String?): String =
    createHTML().hxPartial("#$DESIGN_FILES_LIST_ID", swap = "beforeend") {
        files.forEach { designFileItem(it, modeIndex) }
    }

/** Where a file's variant sits in this form, found by its saved name. Null for the base list. */
private fun DesignFormFile.variantIndexIn(data: DesignFormData): String? {
    variantIndex?.let { return it }
    val name = variant ?: return null
    val modes = data.productionModes.orEmpty()
    // By the name it is saved as, so a file of an unnamed way ("Way 2") finds it (MCO-804).
    val saved = modes.savedWayNames()
    return modes.indices
        // A lone way reads back unnamed and is saved as Default.
        .firstOrNull { modes[it].kind == IdeaModeKind.BUILD_TIME && saved[it].ifEmpty { IdeaProductionMode.DEFAULT_MODE_NAME } == name }
        ?.toString()
}

/** The files with the index of the way each was dropped on, as [data] holds the ways. */
fun List<DesignFormFile>.placedIn(data: DesignFormData): List<DesignFormFile> =
    map { it.copy(variantIndex = it.variantIndexIn(data)) }
