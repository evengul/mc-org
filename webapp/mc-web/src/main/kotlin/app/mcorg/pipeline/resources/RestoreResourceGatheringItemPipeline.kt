package app.mcorg.pipeline.resources

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.resources.ResourceSourceType
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.project.resources.GetItemsInWorldVersionStep
import app.mcorg.pipeline.project.commonsteps.GetProjectsInWorldStep
import app.mcorg.pipeline.resources.commonsteps.ResourceSourceAssignment
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.utils.getProjectId
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import java.sql.PreparedStatement
import java.sql.Types

/**
 * The undo of a removed target (MCO-615): POST `/resources/gathering/restore` with the row as the
 * removal's undo toast captured it, answered with the re-derived `#project-content`.
 *
 * Everything the player set comes back — item, amount, ignored, and the source (manual or a
 * linked project). Progress and plan choices never left: they are keyed by (project, item), not by
 * the row. The row gets a new id; nothing references it, and the table orders by amount and name.
 *
 * The values come from the client, so they pass the same checks a new target does: an item in this
 * world's version, an amount of at least 1, and a linked project in this world. A target for the
 * same item added in the meantime is refused rather than doubled.
 */
suspend fun ApplicationCall.handleRestoreResourceGatheringItem() {
    val parameters = receiveParameters()
    val worldId = getWorldId()
    val projectId = getProjectId()
    val validItems = GetItemsInWorldVersionStep.process(worldId).getOrNull() ?: emptyList()

    handlePipeline(
        onSuccess = { respondHtml(listRerenderFragment(worldId, projectId) ?: return@handlePipeline) }
    ) {
        val target = ValidateCreateResourceGatheringItemInputStep(validItems).run(parameters)
        val source = ValidateRestoredSourceStep(GetProjectsInWorldStep(projectId).run(worldId)).run(parameters)
        val restore = RestoredResource(target, source, ignored = parameters["ignored"]?.toBooleanStrictOrNull() ?: false)
        val id = InsertRestoredResourceStep(projectId).run(restore)
        CacheManager.onResourceGatheringCreated(projectId, id)
        FollowMeasurementStep.afterTargetsChanged(projectId)
    }
}

internal data class RestoredResource(
    val target: CreateResourceGatheringItemInput,
    val source: ResourceSourceAssignment?,
    val ignored: Boolean,
)

/** No `type` is a row that never had a source chosen; anything else is validated as a choice is. */
private class ValidateRestoredSourceStep(
    private val projectsInWorld: List<Pair<Int, String>>,
) : Step<Parameters, AppFailure.ValidationError, ResourceSourceAssignment?> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, ResourceSourceAssignment?> =
        if (input["type"].isNullOrEmpty()) Result.success(null)
        else ValidateResourceSourceInputStep(projectsInWorld).process(input)
}

/**
 * Inserts the row unless the project already has a target for the item: a second Undo of the same
 * removal (a double click, another tab) is refused, not doubled. The check is inside the insert,
 * and the project row is locked first, so two restores of one project run one after the other.
 */
private class InsertRestoredResourceStep(
    private val projectId: Int,
) : Step<RestoredResource, AppFailure, Int> {
    override suspend fun process(input: RestoredResource): Result<AppFailure, Int> {
        val inserted = DatabaseSteps.transaction<RestoredResource, Int?> { tx ->
            Step { r ->
                val locked = DatabaseSteps.query<Int, Unit>(
                    sql = SafeSQL.select("SELECT id FROM projects WHERE id = ? FOR UPDATE"),
                    parameterSetter = { st, id -> st.setInt(1, id) },
                    resultMapper = { },
                    transactionConnection = tx,
                ).process(projectId)
                if (locked is Result.Failure) return@Step locked
                DatabaseSteps.query<RestoredResource, Int?>(
                    sql = SafeSQL.insert(
                        """
                        INSERT INTO resource_gathering (project_id, name, item_id, required, ignored, source_type, solved_by_project_id)
                        SELECT ?, ?, ?, ?, ?, ?, ?
                        WHERE NOT EXISTS (SELECT 1 FROM resource_gathering WHERE project_id = ? AND item_id = ?)
                        RETURNING id
                        """.trimIndent()
                    ),
                    parameterSetter = { st, row -> bind(st, row) },
                    resultMapper = { rs -> if (rs.next()) rs.getInt(1) else null },
                    transactionConnection = tx,
                ).process(r)
            }
        }.process(input)
        return when (inserted) {
            is Result.Failure -> inserted
            is Result.Success -> inserted.value?.let { Result.success(it) } ?: Result.failure(
                AppFailure.ValidationError(
                    listOf(
                        ValidationFailure.CustomValidation(
                            "requiredItemId",
                            "${input.target.name} is already on this project's list again, so there is nothing to undo.",
                        )
                    )
                )
            )
        }
    }

    private fun bind(st: PreparedStatement, r: RestoredResource) {
        st.setInt(1, projectId)
        st.setString(2, r.target.name)
        st.setString(3, r.target.itemId)
        st.setInt(4, r.target.requiredAmount)
        st.setBoolean(5, r.ignored)
        when (val source = r.source) {
            null -> {
                st.setNull(6, Types.VARCHAR)
                st.setNull(7, Types.INTEGER)
            }
            ResourceSourceAssignment.Manual -> {
                st.setString(6, ResourceSourceType.MANUAL.value)
                st.setNull(7, Types.INTEGER)
            }
            is ResourceSourceAssignment.LinkedProject -> {
                st.setString(6, ResourceSourceType.PROJECT.value)
                st.setInt(7, source.projectId)
            }
        }
        st.setInt(8, projectId)
        st.setString(9, r.target.itemId)
    }
}
