package app.mcorg.presentation.templated.dsl

import app.mcorg.domain.model.project.ProjectPhase
import app.mcorg.domain.model.project.ProjectState
import kotlinx.html.FlowContent
import kotlinx.html.span

/** The stored state's name. What a player reads is the [ProjectPhase] label, which splits Open by progress. */
val ProjectState.label: String
    get() = when (this) {
        ProjectState.OPEN -> "Open"
        ProjectState.PAUSED -> "Paused"
        ProjectState.DONE -> "Done"
        ProjectState.SHELVED -> "Shelved"
        ProjectState.DECOMMISSIONED -> "Decommissioned"
    }

val ProjectPhase.label: String
    get() = when (this) {
        ProjectPhase.PLANNED -> "Planned"
        ProjectPhase.BUILDING -> "Building"
        ProjectPhase.PAUSED -> "Paused"
        ProjectPhase.DONE -> "Done"
        ProjectPhase.DECOMMISSIONED -> "Decommissioned"
        ProjectPhase.SHELVED -> "Shelved"
    }

val ProjectPhase.badgeModifier: String
    get() = when (this) {
        ProjectPhase.PLANNED -> "badge--not-started"
        ProjectPhase.BUILDING -> "badge--in-progress"
        ProjectPhase.PAUSED -> "badge--neutral"
        ProjectPhase.DONE -> "badge--done"
        ProjectPhase.DECOMMISSIONED -> "badge--neutral"
        ProjectPhase.SHELVED -> "badge--neutral"
    }

/** A project's phase as a badge: the one way a state is drawn, wherever it appears. */
fun FlowContent.projectStateBadge(phase: ProjectPhase) {
    span("badge ${phase.badgeModifier}") { +phase.label }
}
