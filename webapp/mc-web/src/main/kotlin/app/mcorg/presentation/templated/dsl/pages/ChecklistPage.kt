package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.ProjectMeasurements
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.emptyState
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.quantity
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.sectionHeading
import kotlinx.html.*
import kotlinx.html.stream.createHTML

/**
 * What the checklist is made of: the resources the player defined, largest first (the query's
 * order), with the ones they ignored left out. The plan's intermediate items are not here, only
 * what the build asked for.
 */
internal fun checklistLines(resources: List<ResourceGatheringItem>): List<ResourceGatheringItem> =
    resources.filter { !it.ignored && it.required > 0 }

/** A line is ticked when the plan counts all of it gathered (the plan's "Mark line done"). */
internal fun ResourceGatheringItem.isTicked(): Boolean = collected >= required

fun checklistUrl(worldId: Int, projectId: Int, editing: Boolean = false): String =
    Link.Worlds.world(worldId).project(projectId).checklist().to + if (editing) "?edit=1" else ""

/** The whole checklist page: `/worlds/{w}/projects/{p}/checklist`, and `?edit=1` for edit mode. */
fun checklistPage(
    user: TokenProfile,
    project: Project,
    worldName: String,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    measurements: ProjectMeasurements,
    stackSizes: StackSizes,
    editing: Boolean,
): String = pageShell(
    pageTitle = "${project.name} checklist",
    user = user,
) {
    appHeader(
        worldName = worldName,
        worldId = project.worldId,
        user = user,
        breadcrumbBlock = {
            link("Worlds", "/worlds")
                .link(worldName, Link.Worlds.world(project.worldId).roadmap().to)
                .link(project.name, Link.Worlds.world(project.worldId).project(project.id).to)
                .current("Checklist")
        }
    )
    main {
        container {
            div(checklistClasses(editing)) {
                id = CHECKLIST_ID
                checklistBody(project, resources, plan, measurements, stackSizes, editing)
            }
        }
    }
    // The row-detail panel the edit table opens (resource-panel.js).
    dialog {
        id = "resource-panel"
        div { id = "resource-panel-content" }
    }
}

/**
 * The checklist as an HTMX swap response. It is `#project-content`, the id every resource change
 * already swaps (ignore, remove, undo, the panel's source and variant), so those endpoints answer
 * this page through the same target. [outOfBand] is for a change that is not itself swapping it.
 */
fun checklistFragment(
    project: Project,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    measurements: ProjectMeasurements,
    stackSizes: StackSizes,
    editing: Boolean,
    outOfBand: Boolean = false,
): String = createHTML().div(checklistClasses(editing)) {
    id = CHECKLIST_ID
    if (outOfBand) {
        hxOutOfBands("true")
        attributes["data-out-of-band"] = "true"
    }
    checklistBody(project, resources, plan, measurements, stackSizes, editing)
}

private const val CHECKLIST_ID = "project-content"

private fun checklistClasses(editing: Boolean) = "checklist${if (editing) " checklist--editing" else ""}"

/** What goes inside the checklist's root element: the page wraps it, and so does the swap response. */
private fun FlowContent.checklistBody(
    project: Project,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    measurements: ProjectMeasurements,
    stackSizes: StackSizes,
    editing: Boolean,
) {
    val worldId = project.worldId
    val projectId = project.id
    val lines = checklistLines(resources)
    val ticked = lines.count { it.isTicked() }

    pageHeading(
        title = "Checklist",
        // The count is its own element so a tick can answer with it out of band (MCO-817).
        metaContent = {
            span {
                +"${project.name} · "
                checklistTickedCount(ticked, lines.size)
            }
        },
    ) {
        if (editing) {
            secondaryButton(small = true) {
                type = ButtonType.button
                swapToChecklist(worldId, projectId, editing = false)
                +"Done editing"
            }
        } else {
            secondaryButton(small = true) {
                type = ButtonType.button
                swapToChecklist(worldId, projectId, editing = true)
                +"Edit resources"
            }
        }
    }
    if (editing) {
        resourceEditor(project, resources, plan, measurements)
    } else {
        checklistList(project, lines, measurements, stackSizes)
    }
}

private fun kotlinx.html.BUTTON.swapToChecklist(worldId: Int, projectId: Int, editing: Boolean) {
    val url = checklistUrl(worldId, projectId, editing)
    hxGet(url)
    hxTarget("#project-content")
    hxSwap("outerHTML")
    attributes["hx-push-url"] = url
}

private fun FlowContent.checklistList(
    project: Project,
    lines: List<ResourceGatheringItem>,
    measurements: ProjectMeasurements,
    stackSizes: StackSizes,
) {
    if (lines.isEmpty()) {
        emptyState(
            heading = "No resources yet",
            body = "Add what the build needs, and the checklist is made from it.",
            id = "checklist-empty",
        ) {
            secondaryButton(small = true) {
                type = ButtonType.button
                swapToChecklist(project.worldId, project.id, editing = true)
                +"Edit resources"
            }
        }
        return
    }

    // On a project that follows its chests the counts come from the chests, so a tick would be
    // overwritten by the next sweep: the line shows its state and has no control (CountsFollowChests).
    val followed = measurements.followed != null
    ul("checklist__list") {
        id = "checklist-list"
        lines.forEach { item ->
            li(checklistRowClasses(item)) { checklistRow(project.worldId, project.id, item, followed, stackSizes) }
        }
    }
}

private fun FlowContent.checklistTickedCount(ticked: Int, total: Int) {
    span {
        id = CHECKLIST_TICKED_ID
        +"$ticked of $total ticked"
    }
}

private const val CHECKLIST_TICKED_ID = "checklist-ticked"

/**
 * One line of the checklist. A tick swaps this line, and the heading's count out of band, rather
 * than the whole checklist: nothing else on the page reads a line's progress (MCO-817).
 */
private fun checklistRowClasses(item: ResourceGatheringItem) =
    "checklist__row${if (item.isTicked()) " checklist__row--done" else ""}"

private fun LI.checklistRow(
    worldId: Int,
    projectId: Int,
    item: ResourceGatheringItem,
    followed: Boolean,
    stackSizes: StackSizes,
) {
    val done = item.isTicked()
    val rowId = "checklist-row-${item.id}"
    id = rowId
    val tickId = "checklist-tick-${item.id}"
    input(type = InputType.checkBox, classes = "checklist__tick") {
        id = tickId
        name = "ticked"
        value = "true"
        checked = done
        disabled = followed
        attributes["aria-label"] = "${item.name} gathered"
        if (!followed) {
            hxPatch(Link.Worlds.world(worldId).project(projectId).checklist().tick())
            hxTrigger("change")
            attributes["hx-vals"] = """{"itemId": "${item.itemId}"}"""
            hxTarget("#$rowId")
            hxSwap("outerHTML")
        }
    }
    label("checklist__item") {
        htmlFor = tickId
        itemName(item.itemId, item.name)
    }
    val q = stackSizes.quantityOf(item.itemId, item.required.toLong())
    span("checklist__qty") {
        quantity(q.exact())
        q.unitNote()?.let { span("checklist__note") { +"· $it" } }
    }
}

/**
 * The answer to a tick: the ticked [item]'s line, and the heading's count out of band.
 * [lines] are the checklist's lines with the tick already applied. The tick only exists on a line
 * that does not follow its chests, so the line comes back with its control.
 */
fun checklistTickFragment(
    worldId: Int,
    projectId: Int,
    item: ResourceGatheringItem,
    lines: List<ResourceGatheringItem>,
    stackSizes: StackSizes,
): String =
    createHTML().li(checklistRowClasses(item)) { checklistRow(worldId, projectId, item, followed = false, stackSizes) } +
        createHTML().span {
            id = CHECKLIST_TICKED_ID
            hxOutOfBands("true")
            +"${lines.count { it.isTicked() }} of ${lines.size} ticked"
        }

/**
 * Edit mode: the add form, then the resource table with a quantity input and Ignore and Remove
 * per row, then the ignored section and the schematic upload (MCO-740).
 */
private fun FlowContent.resourceEditor(
    project: Project,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    measurements: ProjectMeasurements,
) {
    div("project-detail__section") {
        div("project-detail__section-header") {
            sectionHeading("Resources")
            div("project-detail__section-actions") {
                ghostButton(small = true) {
                    id = "plan-upload-schematic-btn"
                    type = ButtonType.button
                    attributes["data-open-dialog"] = "resource-schematic-modal"
                    +"Upload schematic"
                }
            }
        }

        div("plan-add-resource-form plan-add-resource-form--visible") {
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
                                name = "q"
                            }
                            div("item-search-results") { id = "plan-item-search-results" }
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
                            +"+ Add"
                        }
                    }
                }
            }
        }

        // The table and the ignored section: every change answers with the whole checklist.
        planResourcesArea(project.worldId, project.id, resources, plan, measurements)

        resourceSchematicModal(project.worldId, project.id, resources.count { it.required > 0 && !it.ignored })
    }
}

/** The checklist's own door on the project page, in the Gathering block. */
fun FlowContent.checklistLink(project: Project) {
    linkButton(ButtonVariant.SECONDARY, small = true, classes = "checklist-link") {
        href = checklistUrl(project.worldId, project.id)
        +"Checklist"
    }
}
