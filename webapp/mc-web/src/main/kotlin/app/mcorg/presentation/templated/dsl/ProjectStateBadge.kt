package app.mcorg.presentation.templated.dsl

import app.mcorg.domain.model.project.ProjectState
import kotlinx.html.FlowContent
import kotlinx.html.span

val ProjectState.label: String
    get() = when (this) {
        ProjectState.PENDING -> "Pending"
        ProjectState.ACTIVE -> "Active"
        ProjectState.PAUSED -> "Paused"
        ProjectState.DONE -> "Done"
        ProjectState.CANCELLED -> "Cancelled"
        ProjectState.ARCHIVED -> "Archived"
        ProjectState.DECOMMISSIONED -> "Decommissioned"
    }

val ProjectState.badgeModifier: String
    get() = when (this) {
        ProjectState.PENDING -> "badge--not-started"
        ProjectState.ACTIVE -> "badge--in-progress"
        ProjectState.PAUSED -> "badge--neutral"
        ProjectState.DONE -> "badge--done"
        ProjectState.CANCELLED -> "badge--neutral"
        ProjectState.ARCHIVED -> "badge--neutral"
        ProjectState.DECOMMISSIONED -> "badge--neutral"
    }

/** A project's state as a badge: the one way a state is drawn, wherever it appears. */
fun FlowContent.projectStateBadge(state: ProjectState) {
    span("badge ${state.badgeModifier}") { +state.label }
}
