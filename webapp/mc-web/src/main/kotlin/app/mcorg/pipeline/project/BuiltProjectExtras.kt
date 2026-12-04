package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.project.resources.GetProductionsViewStep
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.presentation.templated.dsl.pages.ProductionsView

/** What a built project's page needs beyond the plan's inputs (MCO-738). */
internal data class BuiltExtras(val productions: ProductionsView, val asks: FarmAsks?) {
    companion object {
        val NONE = BuiltExtras(ProductionsView(emptyList()), null)
    }
}

/**
 * What a project says it makes, and what the world's plans ask of it. Read only for a Done or
 * Decommissioned project: every other state draws the plan and needs neither, and the asks are
 * only worth loading while the farm supplies, which is Done.
 *
 * A failed read leaves the section out rather than failing the page, as the full page does.
 */
internal suspend fun builtExtrasFor(project: Project): BuiltExtras {
    if (project.state != ProjectState.DONE && project.state != ProjectState.DECOMMISSIONED) return BuiltExtras.NONE
    val productions = GetProductionsViewStep.process(project.id).getOrNull() ?: ProductionsView(emptyList())
    val asks = if (project.state == ProjectState.DONE && productions.suppliedItems.isNotEmpty()) {
        FarmAsks.load(project.worldId, project.id, project.name).getOrNull()
    } else {
        null
    }
    return BuiltExtras(productions, asks)
}
