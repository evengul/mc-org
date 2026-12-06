package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.secondaryButton
import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.presentation.templated.dsl.linkButton
import app.mcorg.presentation.templated.dsl.ButtonVariant
import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.resources.StorageTracking
import app.mcorg.pipeline.project.canPause
import app.mcorg.pipeline.project.shelveTarget
import app.mcorg.presentation.hxConfirm
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.dangerZone
import app.mcorg.presentation.templated.dsl.projectDeletionSentence
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import app.mcorg.presentation.templated.dsl.section
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.InputType
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.stream.createHTML
import kotlinx.html.strong

data class ProjectSettingsData(
    val project: Project,
    val worldName: String,
    val isWorldAdmin: Boolean,
    val tracking: StorageTracking,
    /** What a delete takes with it, for the danger zone's sentence (MCO-730). */
    val deletion: ProjectDeletionCounts = ProjectDeletionCounts(),
)

data class ProjectDeletionCounts(val resources: Int = 0, val tasks: Int = 0, val outputs: Int = 0)

const val STORAGE_TRACKING_SECTION_ID = "project-storage-tracking"

/**
 * A project's settings: what changes how the project behaves, rather than what it is.
 *
 * The name and location stay inline in the project's header, where they are edited often and read
 * every time, and so do the state moves that are routine (Mark done, Resume, Reopen). Pause, Shelve
 * and Decommission are here, where each can say what it does; their way back is in the header. This page holds what is set once and then left alone (MCO-540), and the
 * delete, which used to sit beside the name, one click from a mistake.
 */
fun projectSettingsPage(user: TokenProfile, data: ProjectSettingsData): String = pageShell(
    pageTitle = "${data.project.name} settings",
    user = user,
) {
    val project = data.project
    appHeader(
        worldName = data.worldName,
        worldId = project.worldId,
        user = user,
        isWorldAdmin = data.isWorldAdmin,
        back = HeaderBack(Link.Worlds.world(project.worldId).project(project.id).to, project.name),
        projectSettingsHref = Link.Worlds.world(project.worldId).project(project.id).settings().to,
        breadcrumbBlock = {
            link("Worlds", "/worlds")
                .link(data.worldName, Link.Worlds.world(project.worldId).roadmap().to)
                .link(project.name, Link.Worlds.world(project.worldId).project(project.id).to)
                .current("Settings")
        }
    )
    main {
        container {
            pageHeading(title = "${project.name} settings")
            div("settings-page__sections") {
                section(
                    title = "Chest counts",
                    card = true,
                ) {
                    storageTrackingSection(project.worldId, project.id, data.tracking)
                }
                // None of these is a danger zone: each is undone from the project's header, so the
                // page asks for no confirmation and draws no warning (MCO-732).
                if (canPause(project.state)) pauseSection(project)
                if (project.state == ProjectState.DONE) {
                    decommissionSection(project, data.deletion.outputs)
                } else if (shelveTarget(project.state) != null) {
                    shelveSection(project)
                }
                if (data.isWorldAdmin) {
                    dangerZone(
                        title = "Delete project",
                        sentence = projectDeletionSentence(
                            resources = data.deletion.resources,
                            tasks = data.deletion.tasks,
                            outputs = data.deletion.outputs,
                        ),
                    ) {
                        dangerButton {
                            type = ButtonType.button
                            hxDeleteWithConfirm(
                                url = Link.Worlds.world(project.worldId).project(project.id).to,
                                title = "Delete project",
                                confirmLabel = "Delete project",
                                description = "\"${project.name}\" is deleted with its tasks, resources and progress.",
                                confirmText = project.name,
                            )
                            +"Delete project"
                        }
                    }
                }
            }
        }
    }
}

private fun FlowContent.pauseSection(project: Project) {
    section(title = "Pause project", card = true) {
        form(classes = "settings-form") {
            hxPost(Link.Worlds.world(project.worldId).project(project.id).settings().to + "/pause")
            p("settings-form__helper") {
                +"For a break, not for good: Next up and the roadmap skip it until you resume. "
                +"Its resources and progress are kept. Resume from the project's header."
            }
            secondaryButton(small = true) {
                type = ButtonType.submit
                +"Pause project"
            }
            fieldError("state")
        }
    }
}

private fun FlowContent.shelveSection(project: Project) {
    section(title = "Shelve project", card = true) {
        form(classes = "settings-form") {
            hxPost(Link.Worlds.world(project.worldId).project(project.id).settings().to + "/shelve")
            p("settings-form__helper") {
                +"It leaves the plan and waits under Shelved at the foot of the roadmap. Its resources and progress are kept. "
                +"Take off the shelf from the project's header."
            }
            secondaryButton(small = true) {
                type = ButtonType.submit
                +"Shelve project"
            }
            fieldError("state")
        }
    }
}

private fun FlowContent.decommissionSection(project: Project, outputs: Int) {
    section(title = "Decommission farm", card = true) {
        form(classes = "settings-form") {
            hxPost(Link.Worlds.world(project.worldId).project(project.id).settings().to + "/decommission")
            p("settings-form__helper") {
                +("Its " + (if (outputs == 1) "1 output stops" else "$outputs outputs stop") + " counting as supply, " +
                    "and it moves to Stopped on the roadmap. When it works again, mark it Back in use from the project's header.")
            }
            div("input-group") {
                label {
                    htmlFor = "decommission-reason"
                    +"Why it stopped"
                }
                input(type = InputType.text, name = "reason", classes = "form-control") {
                    id = "decommission-reason"
                    maxLength = "200"
                    placeholder = "Moved base, broke in a version upgrade"
                }
                p("settings-form__helper subtle") { +"Optional. It is shown beside the farm on the roadmap." }
                fieldError("reason")
            }
            secondaryButton(small = true) {
                type = ButtonType.submit
                +"Decommission farm"
            }
            fieldError("state")
        }
    }
}

fun storageTrackingSectionHtml(worldId: Int, projectId: Int, tracking: StorageTracking): String =
    createHTML().div {
        storageTrackingSection(worldId, projectId, tracking)
    }.removePrefix("<div>").removeSuffix("</div>")

/**
 * The Storage-tracked switch (MCO-540), named for what it does rather than for the mechanism.
 *
 * One button, not a checkbox: the two directions say different things — turning it on replaces
 * every typed count and is confirmed with exactly that; turning it off changes no number at all —
 * and a checkbox can only say "on" and "off".
 *
 * With nothing tagged the button is disabled, and the reason sits beside it rather than arriving
 * as an error after the click. The server refuses the same case regardless.
 */
private fun FlowContent.storageTrackingSection(worldId: Int, projectId: Int, tracking: StorageTracking) {
    form(classes = "settings-form project-settings__tracking") {
        id = STORAGE_TRACKING_SECTION_ID
        hxPatch(Link.Worlds.world(worldId).project(projectId).settings().to + "/storage-tracked")
        hxTarget("#$STORAGE_TRACKING_SECTION_ID")
        hxSwap("outerHTML")
        // On the form, because the form is what sends the request. Only the direction that
        // replaces numbers asks; turning it off changes none.
        if (!tracking.tracked && tracking.readableContainers > 0) {
            hxConfirm(
                title = "Use chest counts",
                confirmLabel = "Use chest counts",
                description = "Every count on this project will follow its tagged chests, and an item in none of them will read 0.",
                warning = "This replaces the counts you typed. Turning it off again does not bring them back.",
            )
        }

        input(type = InputType.hidden, name = "tracked") { value = (!tracking.tracked).toString() }

        if (tracking.tracked) {
            p("project-settings__state") {
                strong { +"Counted from chests." }
                +" Every count on this project follows its ${chests(tracking.readableContainers)}; "
                +"an item in none of them counts as 0. Counts can't be typed while they come from chests."
            }
            p("settings-form__helper") {
                +"Turning this off keeps every count where it is, and lets you type them again."
            }
            secondaryButton(small = true) {
                type = ButtonType.submit
                +"Type counts by hand instead"
            }
        } else {
            p("project-settings__state") {
                strong { +"Typed by hand." }
                +" Tagged chests show what they hold beside each count, and you choose whether to use it."
            }
            if (tracking.readableContainers == 0) {
                p("settings-form__helper") {
                    +if (tracking.taggedContainers == 0) {
                        "Tag a chest to this project in game with the Seam mod to let its chests drive the counts."
                    } else {
                        "None of the ${chests(tracking.taggedContainers)} has been read by the server yet. " +
                            "Once one has, its contents can drive the counts."
                    }
                }
                primaryButton(small = true) {
                    type = ButtonType.submit
                    disabled = true
                    +"Count from chests"
                }
            } else {
                p("settings-form__helper") {
                    +"Once your tagging is complete, let the ${chests(tracking.readableContainers)} drive the counts. "
                    +"Each sweep then sets every count to what the chests hold."
                }
                primaryButton(small = true) {
                    type = ButtonType.submit
                    +"Count from chests"
                }
            }
        }
        fieldError("storageTracked")
    }
}

private fun chests(count: Int) = if (count == 1) "1 tagged chest" else "$count tagged chests"
