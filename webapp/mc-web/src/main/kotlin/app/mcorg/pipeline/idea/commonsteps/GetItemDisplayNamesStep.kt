package app.mcorg.pipeline.idea.commonsteps

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure

/**
 * Catalog names for a handful of item ids, as stored — `(Item)` / `(Block)` suffix included.
 *
 * For a draft's rows (MCO-445), which the draft JSON keeps as ids only. Names are per-version, and
 * any version's name will do for display, so this takes the highest one rather than filtering on
 * the draft's version range — the same rule as the idea page's material list. It also means an id
 * the draft's range no longer carries still gets its name if any version has it.
 *
 * An id no version has is absent from the map; callers fall back to tidying the id.
 */
object GetItemDisplayNamesStep : Step<Set<String>, AppFailure.DatabaseError, Map<String, String>> {
    override suspend fun process(input: Set<String>): Result<AppFailure.DatabaseError, Map<String, String>> {
        if (input.isEmpty()) return Result.success(emptyMap())
        return DatabaseSteps.query<Set<String>, Map<String, String>>(
            sql = SafeSQL.select(
                """
                SELECT DISTINCT ON (item_id) item_id, item_name
                FROM minecraft_items
                WHERE item_id = ANY(?)
                ORDER BY item_id, version DESC
                """.trimIndent()
            ),
            parameterSetter = { statement, ids ->
                statement.setArray(1, statement.connection.createArrayOf("text", ids.toTypedArray()))
            },
            resultMapper = { rs ->
                buildMap { while (rs.next()) put(rs.getString("item_id"), rs.getString("item_name")) }
            },
        ).process(input)
    }
}
