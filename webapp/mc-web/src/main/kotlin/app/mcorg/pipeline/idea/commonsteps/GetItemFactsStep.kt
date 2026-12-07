package app.mcorg.pipeline.idea.commonsteps

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.minecraft.StackSizes

/** What a design's page needs to draw one item: its catalog name, and how far it stacks. */
data class ItemFacts(val name: String?, val stackSize: Int?)

/** The stack sizes in [facts], for writing counts in boxes and stacks (MCO-707). */
fun Map<String, ItemFacts>.stackSizes(): StackSizes =
    StackSizes(mapNotNull { (id, f) -> f.stackSize?.let { id to it } }.toMap())

/**
 * Names and stack sizes for the items a design mentions. A design belongs to no world, so there
 * is no one version to read them in: like [GetItemDisplayNamesStep] this takes the highest version
 * that has the item, preferring one whose stack size is known (a version not yet re-ingested has
 * NULL there, and a plain count is right where a guess at 64 is not).
 *
 * An id no version has is absent from the map.
 */
object GetItemFactsStep : Step<Set<String>, AppFailure.DatabaseError, Map<String, ItemFacts>> {
    override suspend fun process(input: Set<String>): Result<AppFailure.DatabaseError, Map<String, ItemFacts>> {
        if (input.isEmpty()) return Result.success(emptyMap())
        return DatabaseSteps.query<Set<String>, Map<String, ItemFacts>>(
            sql = SafeSQL.select(
                """
                SELECT DISTINCT ON (item_id) item_id, item_name, max_stack_size
                FROM minecraft_items
                WHERE item_id = ANY(?)
                ORDER BY item_id, (max_stack_size IS NULL), version DESC
                """.trimIndent()
            ),
            parameterSetter = { statement, ids ->
                statement.setArray(1, statement.connection.createArrayOf("text", ids.toTypedArray()))
            },
            resultMapper = { rs ->
                buildMap {
                    while (rs.next()) {
                        val stack = rs.getInt("max_stack_size").takeUnless { rs.wasNull() }
                        put(rs.getString("item_id"), ItemFacts(rs.getString("item_name"), stack))
                    }
                }
            },
        ).process(input)
    }
}
