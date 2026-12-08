package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.pipeline.minecraft.StackSizes
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.presentation.templated.dsl.addTaskInline
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.itemName
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.taskList
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.TD
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import kotlinx.html.ul

/** A built project: finished, or finished and since stopped. It has nothing left to plan. */
internal val Project.isBuilt: Boolean
    get() = state == ProjectState.DONE || state == ProjectState.DECOMMISSIONED

/** "785 / hour": rates are written the same way everywhere (MCO-738). */
internal fun ratePerHourText(ratePerHour: Int): String =
    if (ratePerHour > 0) "${"%,d".format(Locale.ROOT, ratePerHour)} / hour" else "rate unknown"

/**
 * The page of a built project (MCO-738): what it makes, what it feeds, and no gathering plan.
 *
 * - Done with productions: MAKES, then USES when the farm eats anything (MCO-452), then FEEDS.
 * - Done with none listed: one sentence and a way to add them. Seam cannot tell a farm with no
 *   rates from a base, so one page serves both.
 * - Decommissioned: MADE, a muted record, with what the state means.
 *
 * No gathering plan, no "What I need" and no Tasks section. A quiet "+ Add a task" stays for
 * upkeep or a rebuild, and a task added shows as a short list above it.
 */
internal fun FlowContent.builtProjectContent(
    project: Project,
    tasks: List<ActionTask>,
    productions: ProductionsView,
    asks: FarmAsks?,
    stackSizes: StackSizes,
) {
    div("built") {
        when {
            project.state == ProjectState.DECOMMISSIONED -> madeRecord(project, productions)
            productions.productions.isEmpty() -> nothingMade(project)
            else -> {
                farmMakes(project, productions)
                farmUses(project, productions)
                farmFeeds(
                    project.worldId, asks,
                    made = productions.suppliedItems.map { it.itemId to it.name },
                    stackSizes = stackSizes,
                )
            }
        }
        builtTasks(project, tasks)
    }
}

private fun productionPanelUrl(project: Project) = "${productionsBase(project.worldId, project.id)}/panel"

private fun usesPanelUrl(project: Project) = "${usesBase(project.worldId, project.id)}/panel"

/** Done, and nothing listed as made. */
private fun FlowContent.nothingMade(project: Project) {
    div("built__empty") {
        id = "built-nothing-made"
        p("built__empty-text") {
            +"Nothing is listed as made here. If it is a farm, add what it makes and how much an hour, and the other plans collect from it."
        }
        ghostButton(small = true) {
            type = ButtonType.button
            attributes["data-production-panel-url"] = productionPanelUrl(project)
            +"+ Add what it makes"
        }
    }
}

/**
 * MAKES: item, mode and rate per hour, the mode column only where the farm has modes. Mode sits in
 * the middle, as on the design page and the import review, so all three tables read alike (MCO-452).
 */
private fun FlowContent.farmMakes(project: Project, view: ProductionsView) {
    val modeName = view.modes.associate { it.id to it.name }
    val hasModes = view.modes.isNotEmpty()
    div("built__makes") {
        id = "farm-makes"
        div("built__head") {
            sectionHeading("Makes")
            div("built__head-actions") {
                ghostButton(small = true) {
                    type = ButtonType.button
                    attributes["data-production-panel-url"] = productionPanelUrl(project)
                    +"Edit what it makes"
                }
                // A farm that uses nothing has no Uses section to carry this button, so the way
                // in sits beside Makes' own (MCO-452). The dialog is the same one Makes opens.
                if (view.uses.isEmpty()) ghostButton(small = true) {
                    type = ButtonType.button
                    attributes["data-production-panel-url"] = usesPanelUrl(project)
                    +"+ What it uses"
                }
            }
        }
        table("data-table makes-table") {
            thead {
                tr {
                    th { +"Item" }
                    if (hasModes) th { +"Mode" }
                    th { +"Rate" }
                }
            }
            tbody {
                view.productions.forEach { production ->
                    tr {
                        td("makes-table__item") {
                            label("Item")
                            itemName(production.itemId, production.name)
                        }
                        if (hasModes) td("makes-table__mode") {
                            label("Mode")
                            +(production.modeId?.let { modeName[it] } ?: "")
                        }
                        td("makes-table__rate") {
                            label("Rate")
                            +ratePerHourText(production.ratePerHour)
                        }
                    }
                }
            }
        }
    }
}

/**
 * USES (MCO-452, board U3): what the farm eats while it runs, in MAKES' columns, and one sentence
 * saying Seam plans none of it. Absent when it uses nothing, which is most farms.
 */
private fun FlowContent.farmUses(project: Project, view: ProductionsView) {
    if (view.uses.isEmpty()) return
    val modeName = view.modes.associate { it.id to it.name }
    val rows = useRows(
        view.uses.map { ModeUse(it.itemId, it.modeId?.let(modeName::get), it.ratePerHour) },
        allModes = view.modes.map { it.name },
    )
    val names = view.uses.associate { it.itemId to it.name }
    val hasModes = rows.any { it.modes != null }
    div("built__uses") {
        id = "farm-uses"
        div("built__head") {
            sectionHeading("Uses")
            ghostButton(small = true) {
                type = ButtonType.button
                attributes["data-production-panel-url"] = usesPanelUrl(project)
                +"Edit what it uses"
            }
        }
        table("data-table makes-table") {
            thead {
                tr {
                    th { +"Item" }
                    if (hasModes) th { +"Mode" }
                    th { +"Rate" }
                }
            }
            tbody {
                rows.forEach { row ->
                    tr {
                        td("makes-table__item") {
                            label("Item")
                            itemName(row.itemId, names[row.itemId] ?: row.itemId)
                        }
                        if (hasModes) td("makes-table__mode") {
                            label("Mode")
                            +(row.modes ?: "")
                        }
                        td("makes-table__rate") {
                            label("Rate")
                            val rate = useRateText(row.ratePerHour)
                            if (rate != null) +rate else span("makes-table__unmeasured") { +"not measured" }
                        }
                    }
                }
            }
        }
        p("built__uses-note") { +USES_NOT_PLANNED }
    }
}

private fun TD.label(text: String) {
    attributes["data-label"] = text
}

/** MADE: the record of what a stopped project supplied, muted, and what the state means. */
private fun FlowContent.madeRecord(project: Project, view: ProductionsView) {
    val modeName = view.modes.associate { it.id to it.name }
    div("built__made") {
        id = "farm-made"
        sectionHeading("Made")
        if (view.productions.isEmpty()) {
            p("built__muted") { +"Nothing was listed as made here." }
        } else {
            ul("made-record") {
                view.productions.forEach { production ->
                    li("made-record__row") {
                        itemName(production.itemId, production.name, classes = "made-record__item")
                        span("made-record__rate") {
                            +ratePerHourText(production.ratePerHour)
                            production.modeId?.let { modeName[it] }?.let { +" · $it" }
                        }
                    }
                }
            }
        }
        p("built__muted") {
            val since = project.decommissionedAt?.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))
            +(if (since != null) "Decommissioned $since. " else "")
            project.decommissionReason?.takeIf { it.isNotBlank() }?.let { +"$it. " }
            +"None of this supplies other plans now. Back in use makes it Done again, and they collect from it."
        }
    }
}

/** Upkeep or a rebuild: tasks when there are some, and always a quiet way to add one. */
private fun FlowContent.builtTasks(project: Project, tasks: List<ActionTask>) {
    div("built__tasks") {
        if (tasks.isNotEmpty()) {
            taskList(project.worldId, project.id, tasks)
        } else {
            // The add form appends to #task-list, so it has to exist even with nothing in it.
            ul("task-list") { id = "task-list" }
        }
        addTaskInline(project.worldId, project.id, label = "+ Add a task")
    }
}
