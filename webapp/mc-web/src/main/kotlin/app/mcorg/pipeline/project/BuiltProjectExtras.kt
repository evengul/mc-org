package app.mcorg.pipeline.project

import app.mcorg.domain.model.project.Project
import app.mcorg.pipeline.project.resources.GetProjectUsesStep
import app.mcorg.presentation.templated.dsl.pages.ProductionsView
import app.mcorg.presentation.templated.dsl.pages.isBuilt

/**
 * [this] with the farm's uses (MCO-452) when [project] is built, the one page that shows them. A
 * failed read leaves the section out, as for the productions.
 */
internal suspend fun ProductionsView.withUsesIfBuilt(project: Project): ProductionsView =
    if (project.isBuilt) copy(uses = GetProjectUsesStep.process(project.id).getOrNull().orEmpty()) else this
