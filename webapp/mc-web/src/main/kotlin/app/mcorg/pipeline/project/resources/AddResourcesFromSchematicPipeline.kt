package app.mcorg.pipeline.project.resources

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.minecraft.Item
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.project.MapSchematicFilesToMaterialsStep
import app.mcorg.pipeline.project.ParseSchematicStep
import app.mcorg.pipeline.project.ReceiveSchematicStep
import app.mcorg.pipeline.project.SchematicUpload
import app.mcorg.pipeline.project.checklistFragmentFor
import app.mcorg.pipeline.project.isFromChecklist
import app.mcorg.pipeline.resources.commonsteps.GetAllResourceGatheringItemsStep
import app.mcorg.pipeline.resources.FollowMeasurementStep
import app.mcorg.pipeline.resources.listRerenderFragment
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.hxSwap
import app.mcorg.presentation.utils.hxTarget
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart

/**
 * Replaces a project's resource list with the exact material counts from an uploaded
 * Litematica file — the project-page counterpart to "create project from schematic".
 *
 * A schematic is the complete material list for a build, so an upload **replaces** the
 * project's resources rather than merging. The receive/parse/map steps are shared with
 * [app.mcorg.pipeline.project.handleCreateProjectFromSchematic].
 *
 * The answer is the plan region re-derived from the new list, like every other change to a
 * project's resources (MCO-585). It used to be the bare resource table: no plan to group it by,
 * no Chests column, and the breakdown and header still showing the old list's plan (MCO-598).
 */
suspend fun ApplicationCall.handleAddResourcesFromSchematic() {
    val worldId = this.getWorldId()
    val projectId = this.getProjectId()
    val multipart = receiveMultipart()

    val items = GetItemsInWorldVersionStep.process(worldId).getOrNull() ?: emptyList()
    val previousIds = GetAllResourceGatheringItemsStep.process(projectId).getOrNull()?.map { it.id } ?: emptyList()

    handlePipeline(
        onSuccess = {
            // The upload is only offered in the checklist's edit mode (MCO-740), which stays open.
            val fragment = if (isFromChecklist()) {
                checklistFragmentFor(worldId, projectId, editing = true)
            } else {
                listRerenderFragment(worldId, projectId)
            } ?: return@handlePipeline
            // Only on success: a null fragment has already answered with its own error.
            hxTarget("#project-content")
            hxSwap("outerHTML")
            respondHtml(fragment)
        }
    ) {
        val upload = ReceiveSchematicStep.run(multipart)
        val parsed = ParseSchematicStep.run(upload)
        // Multi-file here too (MCO-414): replacing a project's resource list from its schematics
        // has the same problem as creating it from them — a build with a nether side would
        // otherwise replace the whole list with only one dimension's worth of materials.
        val materials = MapSchematicFilesToMaterialsStep(items).run(parsed)
        ReplaceProjectResourcesStep(projectId).run(materials.requirements)

        previousIds.forEach { CacheManager.onResourceGatheringDeleted(projectId, it) }
        // A replaced target list moves every clamp on a tracked project (MCO-540).
        FollowMeasurementStep.afterTargetsChanged(projectId)
        val resources = GetAllResourceGatheringItemsStep.run(projectId)
        resources.forEach { CacheManager.onResourceGatheringCreated(projectId, it.id) }
    }
}

private data class ReplaceProjectResourcesStep(
    val projectId: Int,
) : Step<List<Pair<Item, Int>>, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: List<Pair<Item, Int>>): Result<AppFailure.DatabaseError, Unit> {
        return DatabaseSteps.transaction { connection ->
            object : Step<List<Pair<Item, Int>>, AppFailure.DatabaseError, Unit> {
                override suspend fun process(input: List<Pair<Item, Int>>): Result<AppFailure.DatabaseError, Unit> {
                    val deleteResult = DatabaseSteps.update<List<Pair<Item, Int>>>(
                        sql = SafeSQL.delete("DELETE FROM resource_gathering WHERE project_id = ?"),
                        parameterSetter = { statement, _ -> statement.setInt(1, projectId) },
                        transactionConnection = connection
                    ).process(input)

                    if (deleteResult is Result.Failure) {
                        return Result.Failure(deleteResult.error)
                    }

                    val insertResult = DatabaseSteps.batchUpdate<Pair<Item, Int>>(
                        SafeSQL.insert("""
                            INSERT INTO resource_gathering (project_id, name, required, item_id)
                            VALUES (?, ?, ?, ?)
                        """.trimIndent()),
                        parameterSetter = { statement, requirement ->
                            statement.setInt(1, projectId)
                            statement.setString(2, requirement.first.name)
                            statement.setInt(3, requirement.second)
                            statement.setString(4, requirement.first.id)
                        },
                        transactionConnection = connection
                    ).process(input)

                    if (insertResult is Result.Failure) {
                        return Result.Failure(insertResult.error)
                    }

                    return Result.success(Unit)
                }
            }
        }.process(input)
    }
}
