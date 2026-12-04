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
            checklistContent(project, resources, plan, measurements, stackSizes, editing)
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
): String = createHTML().div {
    if (outOfBand) {
        hxOutOfBands("true")
        attributes["data-out-of-band"] = "true"
    }
    checklistContent(project, resources, plan, measurements, stackSizes, editing, outOfBand)
}

private fun FlowContent.checklistContent(
    project: Project,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan?,
    measurements: ProjectMeasurements,
    stackSizes: StackSizes,
    editing: Boolean,
    alreadyRoot: Boolean = false,
) {
    val worldId = project.worldId
    val projectId = project.id
    val lines = checklistLines(resources)
    val ticked = lines.count { it.isTicked() }

    // The fragment's own div is the root when it is the response; the page wraps it here.
    val body: FlowContent.() -> Unit = {
        pageHeading(
            title = "Checklist",
            meta = "${project.name} · $ticked of ${lines.size} ticked",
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

    if (alreadyRoot) {
        body()
    } else {
        div("checklist${if (editing) " checklist--editing" else ""}") {
            id = "project-content"
            body()
        }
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
            val done = item.isTicked()
            li("checklist__row${if (done) " checklist__row--done" else ""}") {
                id = "checklist-row-${item.id}"
                val tickId = "checklist-tick-${item.id}"
                input(type = InputType.checkBox, classes = "checklist__tick") {
                    id = tickId
                    name = "ticked"
                    value = "true"
                    checked = done
                    disabled = followed
                    attributes["aria-label"] = "${item.name} gathered"
                    if (!followed) {
                        hxPatch(Link.Worlds.world(project.worldId).project(project.id).checklist().tick())
                        hxTrigger("change")
                        attributes["hx-vals"] = """{"itemId": "${item.itemId}"}"""
                        hxTarget("#project-content")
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
        }
    }
}

/**
 * Edit mode: the add form, then the resource table with a quantity input and Ignore and Remove
 * per row, then the ignored section and the schematic upload. What used to be the project page's
 * "What I need" view.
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
                    attributes["onclick"] = "document.getElementById('resource-schematic-modal')?.showModal()"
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
                                attributes["hx-vals"] = "js:{q: this.value}"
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
