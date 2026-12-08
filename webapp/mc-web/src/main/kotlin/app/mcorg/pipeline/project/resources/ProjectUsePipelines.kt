package app.mcorg.pipeline.project.resources

import app.mcorg.domain.model.minecraft.Item
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.ValidationSteps
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.dsl.pages.ProductionsView
import app.mcorg.presentation.templated.dsl.pages.usesPanelFragment
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getProjectProductionUseId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header

/** Validated input for [UpsertProjectUseStep]: a blank rate is "not measured", null, never 0. */
data class ProjectUseInput(
    val itemId: String,
    val name: String,
    val ratePerHour: Int?,
)

/**
 * The uses editor (MCO-452): what a built farm eats while it runs, editable on the project like
 * what it makes, in the same dialog. Imported from the design's modes; a farm recorded by hand
 * starts with none.
 *
 * Nothing here invalidates stored demand, unlike the production endpoints: no plan reads what a
 * farm uses (V2_106_0). The writes still announce `productionsChanged`, so a built page behind the
 * dialog fetches itself again and its Uses table follows.
 */
internal data class ValidateProjectUseInputStep(val validItems: List<Item>) :
    Step<Parameters, AppFailure.ValidationError, ProjectUseInput> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, ProjectUseInput> {
        val itemId = ValidationSteps.required("itemId") { it }.process(input)
            .flatMap { id ->
                ValidationSteps.validateAllowedValues("itemId", validItems.map { it.id }, { it }, ignoreCase = false)
                    .process(id)
            }

        val rateRaw = input["ratePerHour"]?.trim()
        val rate: Result<ValidationFailure, Int?> = when {
            rateRaw.isNullOrEmpty() -> Result.success(null)
            rateRaw.toIntOrNull()?.takeIf { it >= 0 } != null -> Result.success(rateRaw.toInt())
            else -> Result.failure(ValidationFailure.InvalidFormat("ratePerHour", "must be a non-negative integer"))
        }

        val errors = listOfNotNull((itemId as? Result.Failure)?.error, (rate as? Result.Failure)?.error)
        if (errors.isNotEmpty()) return Result.failure(AppFailure.ValidationError(errors))

        val id = (itemId as Result.Success).value
        return Result.success(ProjectUseInput(id, validItems.first { it.id == id }.name, (rate as Result.Success).value))
    }
}

/**
 * Writes one use into one list: the given runtime mode's, or the project's mode-less list. Same
 * shape and reason as [UpsertProjectProductionStep]: each list is unique per item through its own
 * partial index, and ON CONFLICT has to name the one it means.
 */
internal data class UpsertProjectUseStep(val projectId: Int, val modeId: Int?) :
    Step<ProjectUseInput, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: ProjectUseInput): Result<AppFailure.DatabaseError, Int> =
        if (modeId == null) {
            DatabaseSteps.update<ProjectUseInput>(
                sql = SafeSQL.insert("""
                    INSERT INTO project_production_uses (project_id, item_id, name, rate_per_hour)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (project_id, item_id) WHERE mode_id IS NULL
                    DO UPDATE SET rate_per_hour = EXCLUDED.rate_per_hour, name = EXCLUDED.name
                    RETURNING id
                """),
                parameterSetter = { stmt, use ->
                    stmt.setInt(1, projectId)
                    stmt.setString(2, use.itemId)
                    stmt.setString(3, use.name)
                    if (use.ratePerHour == null) stmt.setNull(4, java.sql.Types.INTEGER) else stmt.setInt(4, use.ratePerHour)
                }
            ).process(input)
        } else {
            DatabaseSteps.update<ProjectUseInput>(
                sql = SafeSQL.insert("""
                    INSERT INTO project_production_uses (project_id, mode_id, item_id, name, rate_per_hour)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (mode_id, item_id) WHERE mode_id IS NOT NULL
                    DO UPDATE SET rate_per_hour = EXCLUDED.rate_per_hour, name = EXCLUDED.name
                    RETURNING id
                """),
                parameterSetter = { stmt, use ->
                    stmt.setInt(1, projectId)
                    stmt.setInt(2, modeId)
                    stmt.setString(3, use.itemId)
                    stmt.setString(4, use.name)
                    if (use.ratePerHour == null) stmt.setNull(5, java.sql.Types.INTEGER) else stmt.setInt(5, use.ratePerHour)
                }
            ).process(input)
        }
}

internal data class DeleteProjectUseStep(val projectId: Int) : Step<Int, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Int> =
        DatabaseSteps.update<Int>(
            sql = SafeSQL.delete("DELETE FROM project_production_uses WHERE id = ? AND project_id = ?"),
            parameterSetter = { stmt, id ->
                stmt.setInt(1, id)
                stmt.setInt(2, projectId)
            },
        ).process(input)
}

/** What the uses panel draws: the farm's modes and every use, in two queries. */
internal object GetUsesViewStep : Step<Int, AppFailure.DatabaseError, ProductionsView> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, ProductionsView> =
        GetProjectProductionModesStep.process(input).flatMap { modes ->
            GetProjectUsesStep.process(input).map { uses -> ProductionsView(emptyList(), modes, uses = uses) }
        }
}

suspend fun ApplicationCall.handleGetUsesPanel() {
    val worldId = getWorldId()
    val projectId = getProjectId()
    handlePipeline(onSuccess = { view: ProductionsView -> respondHtml(usesPanelFragment(worldId, projectId, view)) }) {
        GetUsesViewStep.run(projectId)
    }
}

suspend fun ApplicationCall.handleUpsertProjectUse() {
    val parameters = receiveParameters()
    val worldId = getWorldId()
    val projectId = getProjectId()
    val validItems = GetItemsInWorldVersionStep.process(worldId).getOrNull() ?: emptyList()
    handlePipeline(onSuccess = { view: ProductionsView ->
        response.header("HX-Trigger", "productionsChanged")
        respondHtml(usesPanelFragment(worldId, projectId, view))
    }) {
        val input = ValidateProjectUseInputStep(validItems).run(parameters)
        // The same rule as a production: a mode is required when the farm has modes, and refused
        // when it has none.
        val modeId = ValidateProductionModeStep(projectId).run(parameters)
        UpsertProjectUseStep(projectId, modeId).run(input)
        GetUsesViewStep.run(projectId).copy(lastModeId = modeId)
    }
}

suspend fun ApplicationCall.handleDeleteProjectUse() {
    val worldId = getWorldId()
    val projectId = getProjectId()
    val useId = getProjectProductionUseId()
    handlePipeline(onSuccess = { view: ProductionsView ->
        response.header("HX-Trigger", "productionsChanged")
        respondHtml(usesPanelFragment(worldId, projectId, view))
    }) {
        DeleteProjectUseStep(projectId).run(useId)
        GetUsesViewStep.run(projectId)
    }
}
