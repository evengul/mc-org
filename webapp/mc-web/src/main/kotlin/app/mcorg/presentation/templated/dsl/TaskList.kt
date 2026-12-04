package app.mcorg.presentation.templated.dsl

import app.mcorg.domain.model.task.ActionTask
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.hxOnSuccess
import app.mcorg.presentation.hxPatch
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import kotlinx.html.*
import kotlinx.html.stream.createHTML

fun FlowContent.taskList(
    worldId: Int,
    projectId: Int,
    tasks: List<ActionTask>,
    block: FlowContent.() -> Unit = {}
) {
    ul("task-list") {
        id = "task-list"
        if (tasks.isEmpty()) {
            li("task-list__empty") {
                id = "task-list-empty"
                emptyNote("No tasks yet.")
            }
        }
        tasks.forEach { task ->
            li {
                taskRowItem(worldId, projectId, task)
            }
        }
        block()
    }
}

/**
 * [leading] is drawn first inside the row: the plan's Arrange buttons (MCO-736), which belong to the
 * row's own `li` because a row's attributes cannot be set once something has been written in it.
 */
fun LI.taskRowItem(worldId: Int, projectId: Int, task: ActionTask, leading: (FlowContent.() -> Unit)? = null) {
    classes = setOf("task-row")
    id = "task-row-${task.id}"
    leading?.invoke(this)
    label("task-row__label") {
        input(type = InputType.checkBox, classes = "task-checkbox") {
            id = "task-${task.id}-complete"
            checked = task.completed
            hxPatch("/worlds/$worldId/projects/$projectId/tasks/${task.id}/complete")
            hxTarget("#task-row-${task.id}")
            hxSwap("outerHTML")
        }
        span("task-row__name${if (task.completed) " task-row__name--done" else ""}") {
            +task.name
        }
    }
    button(classes = "task-row__delete-btn") {
        type = ButtonType.button
        hxDeleteWithConfirm(
            url = "/worlds/$worldId/projects/$projectId/tasks/${task.id}",
            title = "Delete task",
            confirmLabel = "Delete",
            description = "\"${task.name}\" will be permanently deleted."
        )
        hxTarget("#task-row-${task.id}")
        hxSwap("delete")
        +"×"
    }
}

fun taskRowFragment(worldId: Int, projectId: Int, task: ActionTask): String =
    createHTML().li {
        taskRowItem(worldId, projectId, task)
    }

fun FlowContent.addTaskInline(worldId: Int, projectId: Int, label: String = "+ Add task") {
    div("add-task-inline") {
        id = "add-task-inline"
        secondaryButton(small = true, classes = "add-task-inline__trigger") {
            type = ButtonType.button
            attributes["onclick"] = """
                var f=document.getElementById('add-task-form');
                f.classList.toggle('add-task-inline--visible');
                if(f.classList.contains('add-task-inline--visible'))f.querySelector('input').focus();
            """.trimIndent()
            +label
        }
        form(classes = "add-task-inline__form") {
            id = "add-task-form"
            attributes["hx-post"] = "/worlds/$worldId/projects/$projectId/tasks"
            // The answer is the whole plan: a new task goes to the bottom of it, and where that is
            // depends on where the Gathering block sits (MCO-736).
            attributes["hx-target"] = "#project-content"
            attributes["hx-swap"] = "outerHTML"
            hxOnSuccess("this.reset(); this.classList.remove('add-task-inline--visible');")
            input(type = InputType.text, classes = "add-task-inline__input") {
                name = "name"
                placeholder = "Task name..."
                minLength = "3"
                maxLength = "100"
                attributes["onkeydown"] =
                    "if(event.key==='Escape'){this.form.reset();this.form.classList.remove('add-task-inline--visible');}"
            }
            primaryButton(small = true) {
                type = ButtonType.submit
                +"Add"
            }
        }
    }
}
