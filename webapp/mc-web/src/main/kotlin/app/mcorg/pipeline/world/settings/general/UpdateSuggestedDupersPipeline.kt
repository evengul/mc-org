package app.mcorg.pipeline.world.settings.general

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import io.ktor.http.Parameters

/** Which dupers this world's farm suggestions include (MCO-484). */
data class SuggestedDupers(val tnt: Boolean, val blocks: Boolean)

/**
 * Two checkboxes. An unticked box is not posted at all, so a missing field is "leave these out",
 * not "unchanged": the General form posts every field on every Save.
 */
object ReadSuggestedDupersStep : Step<Parameters, Nothing, SuggestedDupers> {
    override suspend fun process(input: Parameters): Result<Nothing, SuggestedDupers> = Result.success(
        SuggestedDupers(
            tnt = input["suggestTntDupers"] != null,
            blocks = input["suggestBlockDupers"] != null,
        )
    )
}

/**
 * Stores the choice. Nothing is invalidated: farm suggestions are read on each render
 * (`farmSuggestionsFor`), never stored with the plan.
 */
data class UpdateSuggestedDupersStep(val worldId: Int) : Step<SuggestedDupers, AppFailure.DatabaseError, SuggestedDupers> {
    override suspend fun process(input: SuggestedDupers): Result<AppFailure.DatabaseError, SuggestedDupers> =
        DatabaseSteps.update<SuggestedDupers>(
            sql = SafeSQL.update(
                """
                UPDATE world
                SET suggest_tnt_dupers = ?, suggest_block_dupers = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND (suggest_tnt_dupers, suggest_block_dupers) IS DISTINCT FROM (?, ?)
                """.trimIndent()
            ),
            parameterSetter = { statement, dupers ->
                statement.setBoolean(1, dupers.tnt)
                statement.setBoolean(2, dupers.blocks)
                statement.setInt(3, worldId)
                statement.setBoolean(4, dupers.tnt)
                statement.setBoolean(5, dupers.blocks)
            },
        ).process(input).map { input }
}
