package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.resources.ResourceGatheringItem
import app.mcorg.domain.model.task.ActionTask
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.engine.plan.GatheringPlan
import app.mcorg.pipeline.project.ProjectReadiness
import app.mcorg.domain.idea.canBeOpenedBy
import app.mcorg.presentation.hxOutOfBands
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.formatPlainCount
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.progressBar
import app.mcorg.presentation.templated.dsl.projectStateBadge
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.utils.formatAsDate
import app.mcorg.presentation.templated.dsl.Link
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.legend
import kotlinx.html.p
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.span
import kotlinx.html.stream.createHTML

/** One button of the header: a move the project's state allows (MCO-735). */
data class HeaderAction(val label: String, val target: ProjectState, val primary: Boolean = false)

/**
 * The header's buttons are what the project's state allows, and nothing else (MCO-735). Pause,
 * Shelve and Decommission are not here: they sit in project settings (MCO-732; Pause since the
 * mobile round), a deliberate step away, where each can say what it does. Their way back (Resume,
 * Take off the shelf, Back in use) stays here, where a paused project is read.
 *
 * [ready] is [ProjectReadiness.isReady], not whether the offer is still showing: "Not yet" hides
 * the offer on Next up, and the header keeps Mark done either way.
 */
object ProjectHeaderActions {
    fun of(state: ProjectState, ready: Boolean): List<HeaderAction> = when (state) {
        ProjectState.OPEN -> listOfNotNull(
            HeaderAction("Mark done", ProjectState.DONE, primary = true).takeIf { ready },
        )
        ProjectState.PAUSED -> listOf(HeaderAction("Resume", ProjectState.OPEN))
        ProjectState.DONE -> listOf(HeaderAction("Reopen", ProjectState.OPEN))
        ProjectState.DECOMMISSIONED -> listOf(HeaderAction("Back in use", ProjectState.DONE))
        ProjectState.SHELVED -> listOf(HeaderAction("Take off the shelf", ProjectState.OPEN))
    }
}

private const val HEADING_ID = "project-heading"
private const val EDIT_FORM_ID = "project-edit-form"

/**
 * The project's header (MCO-735): the h1 with one meta line of values, and the buttons its state
 * allows. One Edit opens name and location as one form in place; the form is rendered with the
 * page and toggled by a class, so Cancel needs no round trip and a save refreshes the page.
 *
 * The meta line is the state badge and location, then gathered and tasks as two meters that are
 * never one number, then what the state says about itself, then where the project came from.
 */
fun FlowContent.projectHeader(
    project: Project,
    user: TokenProfile,
    resources: List<ResourceGatheringItem>,
    tasks: List<ActionTask>,
    plan: GatheringPlan?,
    progressMap: Map<String, Int>,
    productions: ProductionsView,
) {
    val base = "/worlds/${project.worldId}/projects/${project.id}"
    val ready = ProjectReadiness.isReady(project.state, ProjectReadiness.factsOf(resources, tasks, plan, progressMap))
    val actions = ProjectHeaderActions.of(project.state, ready)
    val (required, collected) = overallProgressTotals(resources, plan, progressMap)

    div("project-heading") {
        id = HEADING_ID
        pageHeading(
            title = project.name,
            metaContent = {
                projectStateBadge(project.phase)
                span("project-heading__location") {
                    val loc = project.location
                    if (loc != null) +"X: ${loc.x}, Z: ${loc.z}" else +"No location set"
                }
                if (required > 0) {
                    div {
                        id = "overall-progress"
                        overallProgressInner(required, collected)
                    }
                }
                // Always drawn, empty without tasks, so a first task has an element to swap into.
                div {
                    id = HEADER_TASKS_ID
                    tasksMeterInner(tasks.count { it.completed }, tasks.size)
                }
                projectStateNote(project)?.let { span("project-heading__note") { +it } }
                projectProductionsField(project, productions)
                importedFromIdea(project, user)
            },
        ) {
            actions.forEach { action ->
                val classes = "project-heading__state"
                val render: kotlinx.html.BUTTON.() -> Unit = {
                    type = ButtonType.button
                    hxPatch("$base/meta/state")
                    attributes["hx-vals"] = """{"state":"${action.target.name}","refresh":"true"}"""
                    hxSwap("none")
                    +action.label
                }
                if (action.primary) primaryButton(small = true, classes = classes, block = render)
                else secondaryButton(small = true, classes = classes, block = render)
            }
            secondaryButton(small = true, classes = "project-heading__edit") {
                type = ButtonType.button
                attributes["aria-controls"] = EDIT_FORM_ID
                attributes["onclick"] =
                    "document.getElementById('$HEADING_ID').classList.add('project-heading--editing');" +
                        "document.getElementById('$EDIT_FORM_ID').querySelector('input').focus();"
                +"Edit"
            }
            linkButton(ButtonVariant.SECONDARY, small = true, classes = "project-detail__settings") {
                href = Link.Worlds.world(project.worldId).project(project.id).settings().to
                +"Settings"
            }
        }
        projectEditForm(project, base)
    }
}

/** What the state says about itself, for the meta line: when it finished, why it stopped, what it skips. */
internal fun projectStateNote(project: Project): String? = when (project.state) {
    ProjectState.DONE -> project.completedAt?.let { "Done since ${it.formatAsDate()}" }
    ProjectState.DECOMMISSIONED -> {
        val since = project.decommissionedAt?.let { "Stopped ${it.formatAsDate()}" } ?: "Stopped"
        project.decommissionReason?.let { "$since: $it" } ?: since
    }
    ProjectState.PAUSED -> "Next up and the roadmap skip it until you resume."
    ProjectState.SHELVED -> "Left off the roadmap."
    ProjectState.OPEN -> null
}

private fun FlowContent.importedFromIdea(project: Project, user: TokenProfile) {
    val idea = project.importedFromIdea ?: return
    if (!idea.canBeOpenedBy(user)) return
    span("project-detail__idea") {
        +"Imported from "
        a(href = Link.Ideas.single(idea.id), classes = "project-detail__idea-link") { +idea.name }
    }
}

/** Name and location as one form: hidden until Edit, saved in one request, which refreshes the page. */
private fun FlowContent.projectEditForm(project: Project, base: String) {
    form(classes = "project-heading__form") {
        id = EDIT_FORM_ID
        hxPatch("$base/meta")
        hxSwap("none")
        // The shared form controls, labelled as every other form is (MCO mobile round): the name, then
        // the location as its own labelled group, since a bare "X" and "Z" do not say what they are.
        div("project-heading__field") {
            label("project-heading__label") { htmlFor = "project-edit-name"; +"Name" }
            input(type = InputType.text, name = "name", classes = "form-control") {
                id = "project-edit-name"
                value = project.name
                attributes["maxlength"] = "100"
                attributes["minlength"] = "3"
                attributes["required"] = "required"
            }
            fieldError("name")
        }
        fieldSet("project-heading__location") {
            legend("project-heading__label") { +"Location (optional)" }
            div("project-heading__coords") {
                coordField("x", "X", project.location?.x)
                coordField("z", "Z", project.location?.z)
            }
            p("project-heading__hint") { +"Block coordinates of the build. Both or neither." }
        }
        div("project-heading__actions") {
            primaryButton {
                type = ButtonType.submit
                +"Save"
            }
            ghostButton {
                type = ButtonType.button
                attributes["onclick"] =
                    "document.getElementById('$HEADING_ID').classList.remove('project-heading--editing');"
                +"Cancel"
            }
        }
    }
}

private fun FlowContent.coordField(name: String, axis: String, value: Int?) {
    div("project-heading__field") {
        label("project-heading__label") { htmlFor = "project-edit-$name"; +axis }
        input(type = InputType.number, name = name, classes = "form-control") {
            id = "project-edit-$name"
            this.value = value?.toString() ?: ""
        }
        fieldError(name)
    }
}

const val HEADER_TASKS_ID = "header-tasks"

/** "Tasks 6 of 8" with its own meter; empty when the project has no tasks. */
internal fun FlowContent.tasksMeterInner(done: Int, total: Int) {
    if (total <= 0) return
    headingMeter("Tasks ${formatPlainCount(done.toLong())} of ${formatPlainCount(total.toLong())}", done.toLong(), total.toLong())
}

/** Header #header-tasks, refreshed out of band after a task is added, ticked or deleted. */
fun headerTasksOobFragment(done: Int, total: Int): String = createHTML().div {
    id = HEADER_TASKS_ID
    hxOutOfBands("outerHTML:#$HEADER_TASKS_ID")
    tasksMeterInner(done, total)
}

/** A label and a thin bar beside it: one measure, never blended with another. */
internal fun FlowContent.headingMeter(label: String, value: Long, max: Long) {
    div("heading-meter") {
        span("heading-meter__label") { +label }
        div("heading-meter__bar") {
            progressBar(value.coerceIn(0, max).toInt(), max.toInt())
        }
    }
}
