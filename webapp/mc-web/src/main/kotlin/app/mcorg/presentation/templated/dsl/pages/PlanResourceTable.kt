package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.presentation.hxDelete
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.formatPlainCount
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.TABLE
import kotlinx.html.TD
import kotlinx.html.TR
import kotlinx.html.button
import kotlinx.html.classes
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import app.mcorg.pipeline.resources.MeasuredStock
import app.mcorg.pipeline.resources.ProjectMeasurements
import app.mcorg.pipeline.resources.FollowedChests
import kotlinx.html.summary
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr

/**
 * Column names, shared by the header and each cell's `data-label`: below 768 px `.data-table`
 * stacks every row into a card and labels each cell from that attribute (MCO-622).
 */
private const val COL_ITEM = "Item"
private const val COL_QTY = "Qty"
private const val COL_CHESTS = "Chests"
private const val COL_ACTIONS = "Actions"

private fun TD.label(text: String) {
    attributes["data-label"] = text
}

fun TR.planResourceRow(
    worldId: Int,
    projectId: Int,
    item: ResourceGatheringItem,
    // No default: every single-row swap replaces the page's row, and a row rendered without its
    // measurement loses its drift chip.
    measured: MeasuredStock?,
    /**
     * Non-null on a storage-tracked project, whose Chests column says where the count comes from.
     * No default, for the same reason as [measured]: a swap that forgot it would put an adopt
     * button back on a project whose counts nobody may set.
     */
    followed: FollowedChests?,
) {
    id = "plan-row-${item.id}"
    attributes["data-resource-id"] = item.id.toString()

    td("plan-resource-table__item") {
        label(COL_ITEM)
        // Row level, not group level: a group header names an ActivityGroup ("Craft", "Loot"),
        // which is not an item and has no glyph to draw. One span, so the mobile card's flex row
        // keeps glyph and name together beside the label.
        itemName(item.itemId, item.name, classes = "plan-resource-table__item-name")
    }
    td("plan-resource-table__qty") {
        label(COL_QTY)
        attributes["data-resource-id"] = item.id.toString()
        attributes["data-current-qty"] = item.required.toString()
        span("plan-resource-table__qty-display") {
            +item.required.toString()
        }
        input(type = InputType.number, classes = "plan-resource-table__qty-input") {
            name = "required"
            min = "1"
            max = "2000000000"
            value = item.required.toString()
            attributes["data-resource-id"] = item.id.toString()
            hxPatch("/worlds/$worldId/projects/$projectId/resources/gathering/${item.id}/required")
            // The response is the whole plan, out of band (the demand changed what it says).
            hxSwap("none")
            // Sent by checklist.js on Enter or blur, once; a native `change` would send it twice.
            hxTrigger("qty-commit")
        }
    }
    td("plan-resource-table__chests") {
        label(COL_CHESTS)
        if (followed != null) {
            followedLabel(measured, followed)
        } else {
            driftCell(worldId, projectId, item, measured)
        }
    }
    td("plan-resource-table__action") {
        label(COL_ACTIONS)
        div("plan-resource-table__action-group") {
            ghostButton(small = true, classes = "plan-resource-table__ignore-btn") {
                type = ButtonType.button
                attributes["title"] = "Ignore: leave it out of the material list and gathering plan"
                attributes["aria-label"] = "Ignore ${item.name}"
                hxPatch("/worlds/$worldId/projects/$projectId/resources/gathering/${item.id}/ignore")
                // The whole plan, not the table: ignoring changes what the plan is.
                hxTarget("#project-content")
                hxSwap("outerHTML")
                +"Ignore"
            }
            ghostButton(small = true, classes = "plan-resource-table__delete-btn") {
                type = ButtonType.button
                attributes["title"] = "Remove from the list. You can undo it"
                attributes["aria-label"] = "Remove ${item.name}"
                hxDelete("/worlds/$worldId/projects/$projectId/resources/gathering/${item.id}?context=plan")
                hxTarget("#project-content")
                hxSwap("outerHTML")
                +"Remove"
            }
        }
    }
}

/** Un-ignore action row: shown in the ignored section (MCO-247), reverses the ignore toggle. */
fun TR.ignoredResourceRow(worldId: Int, projectId: Int, item: ResourceGatheringItem) {
    id = "plan-ignored-row-${item.id}"
    attributes["data-resource-id"] = item.id.toString()

    td("plan-resource-table__item") {
        label(COL_ITEM)
        // One span, so the mobile card's flex row keeps glyph and name together beside the label.
        itemName(item.itemId, item.name, classes = "plan-resource-table__item-name")
    }
    td("plan-resource-table__qty") {
        label(COL_QTY)
        span("plan-resource-table__qty-display") {
            +item.required.toString()
        }
    }
    td("plan-resource-table__chests") { label(COL_CHESTS) }
    td("plan-resource-table__action") {
        label(COL_ACTIONS)
        ghostButton(small = true, classes = "plan-resource-table__unignore-btn") {
            type = ButtonType.button
            attributes["title"] = "Un-ignore: put it back in the material list and gathering plan"
            hxPatch("/worlds/$worldId/projects/$projectId/resources/gathering/${item.id}/ignore")
            hxTarget("#project-content")
            hxSwap("outerHTML")
            +"Un-ignore"
        }
    }
}

/**
 * The resource table. Rendered both inline and as the HTMX swap target for
 * the schematic-upload flow (`outerHTML` swap of `#plan-resource-table`).
 */
/**
 * The resource table, grouped by how you get each item and with its single-item tail folded
 * away (MCO-478). See [ResourceListLayout] for the arithmetic and why the thresholds are what
 * they are.
 *
 * One `<table>` with a `<tbody>` per group, rather than a table per group, so the columns stay
 * aligned down the whole list.
 */
fun FlowContent.planResourceTable(
    worldId: Int,
    projectId: Int,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan? = null,
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
) {
    val layout = ResourceListLayout.of(resources, plan)
    table("data-table plan-resource-table") {
        id = "plan-resource-table"
        if (layout.visibleCount > 0) planResourceTableHead()
        planResourceGroups(worldId, projectId, layout, measurements)
    }
    planFoldedTail(worldId, projectId, layout, measurements)
}

/** Renders the full resource table as a standalone HTML fragment (HTMX swap response). */
fun planResourceTableFragment(
    worldId: Int,
    projectId: Int,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan? = null,
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
): String = createHTML().div {
    val layout = ResourceListLayout.of(resources, plan)
    table("data-table plan-resource-table") {
        id = "plan-resource-table"
        if (layout.visibleCount > 0) planResourceTableHead()
        planResourceGroups(worldId, projectId, layout, measurements)
    }
    planFoldedTail(worldId, projectId, layout, measurements)
}

private fun TABLE.planResourceTableHead() {
    thead {
        tr {
            th { classes = setOf("plan-resource-table__col-item"); +COL_ITEM }
            th { classes = setOf("plan-resource-table__col-qty"); +COL_QTY }
            th { classes = setOf("plan-resource-table__col-chests"); +COL_CHESTS }
            th { classes = setOf("plan-resource-table__col-action") }
        }
    }
}

/**
 * A `<tbody>` per group, each with a header row naming it.
 *
 * `#plan-resource-table-body` — which checklist.js appends a newly added resource to — lands on
 * the "not in the plan yet" group, which is exactly where a resource added by hand belongs
 * until the plan is next derived. That group's tbody is therefore rendered even when empty, so
 * the append target always exists.
 */
private fun TABLE.planResourceGroups(
    worldId: Int,
    projectId: Int,
    layout: ResourceListLayout.Layout,
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
) {
    layout.groups.forEach { group ->
        val isUnplanned = group.group == null
        tbody {
            if (isUnplanned) id = "plan-resource-table-body"
            // With no plan there is nothing to group *by*, and a single "not in the plan yet"
            // heading over the whole list would be noise rather than information.
            if (layout.isGrouped) {
                tr("plan-resource-table__group") {
                    th {
                        attributes["colspan"] = "4"
                        // Two inline spans, laid out by a float rather than flex. The cell
                        // has to keep `display: table-cell` or colspan stops applying and the
                        // heading band ends at the first column instead of spanning the table.
                        span("plan-resource-table__group-name") {
                            // The same namer the breakdown resolution uses, so one group is
                            // never called two things on one page.
                            +(group.group?.let { groupLabel(it) } ?: ResourceListLayout.UNPLANNED_LABEL)
                        }
                        span("plan-resource-table__group-count") {
                            +"${group.rows.size} · ${formatPlainCount(group.items)} items"
                        }
                    }
                }
            }
            group.rows.forEach { item ->
                tr {
                    planResourceRow(worldId, projectId, item, measurements[item.itemId], measurements.followed)
                }
            }
        }
    }
    if (layout.groups.none { it.group == null }) {
        tbody { id = "plan-resource-table-body" }
    }
}

/**
 * The folded tail. A `<details>` cannot live inside a table, so this is a second table beside
 * the first — the same shape [ignoredResourcesSection] already uses.
 */
private fun FlowContent.planFoldedTail(
    worldId: Int,
    projectId: Int,
    layout: ResourceListLayout.Layout,
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
) {
    if (layout.folded.isEmpty()) return
    details("plan-resource-fold") {
        summary("plan-resource-fold__summary") {
            span("plan-resource-fold__label") {
                +"${layout.folded.size} single-item odds and ends"
            }
            span("plan-resource-fold__note") {
                +"${formatPlainCount(layout.foldedItems)} of ${formatPlainCount(layout.totalItems)} items"
            }
        }
        table("data-table plan-resource-table plan-resource-table--folded") {
            tbody {
                id = "plan-resource-folded-body"
                layout.folded.forEach { item ->
                    tr {
                        planResourceRow(worldId, projectId, item, measurements[item.itemId], measurements.followed)
                    }
                }
            }
        }
    }
}

/**
 * The active resource table and the ignored-items section (MCO-247).
 *
 * Never a swap target on its own: every change made from here — ignore, quantity, delete, and the
 * panel's source and variant — changes the plan, so each answers with the whole `#project-content`
 * (MCO-585). Re-rendering just this area would leave the breakdown and the header on the old plan,
 * and needs the plan and the measurements passed in to keep its grouping and its Chests column.
 *
 * Nor can a change answer with only its own row (MCO-817 looked). One row's edit moves others:
 * every group heading counts its rows and items, the single-item tail folds or unfolds as a whole
 * at [ResourceListLayout.MIN_TRIVIA_TO_FOLD], and a row's group is read from the re-derived plan,
 * where a changed quantity or source can change how another item is got. The derivation that
 * answers those is most of the cost, so a row-sized answer would save bytes, not statements.
 */
fun FlowContent.planResourcesArea(
    worldId: Int,
    projectId: Int,
    resources: List<ResourceGatheringItem>,
    plan: GatheringPlan? = null,
    measurements: ProjectMeasurements = ProjectMeasurements.NONE,
) {
    div {
        id = "plan-resources-area"
        planResourceTable(worldId, projectId, resources, plan, measurements)
        ignoredResourcesSection(worldId, projectId, resources)
    }
}

/**
 * Ignored-items section (MCO-247): items the user excluded from the material list and
 * gathering plan, kept visible and reversible via an "Un-ignore" action. Renders nothing
 * when there are no ignored items, so it doesn't clutter the page for the common case.
 */
fun FlowContent.ignoredResourcesSection(worldId: Int, projectId: Int, resources: List<ResourceGatheringItem>) {
    val ignoredResources = resources.filter { it.ignored }
    if (ignoredResources.isEmpty()) return

    div("project-detail__section plan-ignored-section") {
        id = "plan-ignored-section"
        div("project-detail__section-header") {
            sectionHeading("Ignored (${ignoredResources.size})")
        }
        table("data-table plan-resource-table plan-resource-table--ignored") {
            id = "plan-ignored-table"
            tbody {
                id = "plan-ignored-table-body"
                ignoredResources.forEach { item ->
                    tr {
                        ignoredResourceRow(worldId, projectId, item)
                    }
                }
            }
        }
    }
}

/**
 * The drift, in the project page's own table (MCO-539).
 *
 * The field log answers "what am I gathering right now"; this page answers "what does this project
 * need", and the two get read by different people at different moments. A measurement visible only
 * on one of them is a measurement half the audience never sees — which was the whole complaint
 * about it being visible nowhere.
 *
 * Same chip, same rules, one implementation: absent when nothing is tagged and absent when the
 * numbers agree, so this column is empty on a project nobody has tagged rather than a column of
 * apologies.
 */
private fun FlowContent.driftCell(
    worldId: Int,
    projectId: Int,
    item: ResourceGatheringItem,
    measured: MeasuredStock?,
) {
    driftChip(
        worldId = worldId,
        projectId = projectId,
        rowId = "plan-row-${item.id}",
        resourceId = item.id,
        itemName = item.name,
        current = item.collected,
        measured = measured,
    )
}
