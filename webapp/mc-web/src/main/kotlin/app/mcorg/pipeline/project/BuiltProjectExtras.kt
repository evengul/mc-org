package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.project.resources.GetProductionsViewStep
import app.mcorg.pipeline.project.resources.GetProjectUsesStep
import app.mcorg.pipeline.resources.FarmAsks
import app.mcorg.presentation.templated.dsl.pages.ProductionsView
import app.mcorg.presentation.templated.dsl.pages.isBuilt

/** What a built project's page needs beyond the plan's inputs (MCO-738). */
internal data class BuiltExtras(val productions: ProductionsView, val asks: FarmAsks?) {
    companion object {
        val NONE = BuiltExtras(ProductionsView(emptyList()), null)
    }
}

/**
 * What a project says it makes, and what the world's plans ask of it. The productions are read for
 * every state — a built page draws them, and an unbuilt project with nothing else planned must not
 * be called empty when it says what it makes (MCO-739). The asks are only worth loading while the
 * farm supplies, which is Done.
 *
 * A failed read leaves the section out rather than failing the page, as the full page does.
 */
internal suspend fun builtExtrasFor(project: Project): BuiltExtras {
    val productions = (GetProductionsViewStep.process(project.id).getOrNull() ?: ProductionsView(emptyList()))
        .withUsesIfBuilt(project)
    val asks = if (project.state == ProjectState.DONE && productions.suppliedItems.isNotEmpty()) {
        FarmAsks.load(project.worldId, project.id, project.name).getOrNull()
    } else {
        null
    }
    return BuiltExtras(productions, asks)
}

/**
 * [this] with the farm's uses (MCO-452) when [project] is built, the one page that shows them. A
 * failed read leaves the section out, as for the productions.
 */
internal suspend fun ProductionsView.withUsesIfBuilt(project: Project): ProductionsView =
    if (project.isBuilt) copy(uses = GetProjectUsesStep.process(project.id).getOrNull().orEmpty()) else this
