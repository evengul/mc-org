package app.mcorg.pipeline.minecraft

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.presentation.templated.dsl.Quantity

/**
 * How far each item stacks in one world's Minecraft version (MCO-706's `max_stack_size`), so a
 * count can be written in the boxes and stacks a player fills (MCO-707).
 *
 * An item missing from the map has an unknown stack size, and [quantityOf] then gives a plain
 * count: a version not yet re-ingested has NULL in every row, and guessing 64 would tell someone
 * to fill a box with banners that holds a quarter of what it says.
 *
 * Passed to every surface that writes a quantity as a required parameter, never defaulted: a
 * forgotten caller would draw plain counts, which rule 5 makes look correct, so no test would see it.
 */
class StackSizes(private val byItem: Map<String, Int>) {
    fun of(itemId: String): Int? = byItem[itemId]

    fun quantityOf(itemId: String, count: Long): Quantity = Quantity(count, of(itemId))

    companion object {
        /** Every count plain. For tests and for surfaces that draw no item counts. */
        val UNKNOWN = StackSizes(emptyMap())
    }
}

/**
 * A world's stack sizes, or [StackSizes.UNKNOWN] when they can't be read: a failed read draws plain
 * counts, which are right, rather than failing the page.
 */
suspend fun stackSizesForWorld(worldId: Int): StackSizes =
    GetStackSizesForWorldStep.process(worldId).getOrNull() ?: StackSizes.UNKNOWN

/** [stackSizesForWorld] for a caller that has already read the world's version (MCO-814). */
suspend fun stackSizesForVersion(version: String?): StackSizes =
    version?.let { GetStackSizesForVersionStep.process(it).getOrNull() } ?: StackSizes.UNKNOWN

private val GetStackSizesForVersionStep = DatabaseSteps.query<String, StackSizes>(
    sql = SafeSQL.select("SELECT item_id, max_stack_size FROM minecraft_items WHERE version = ? AND max_stack_size IS NOT NULL"),
    parameterSetter = { statement, version -> statement.setString(1, version) },
    resultMapper = { rs ->
        StackSizes(
            buildMap {
                while (rs.next()) put(rs.getString("item_id"), rs.getInt("max_stack_size"))
            }
        )
    }
)

/** A world's stack sizes, by world id. Not cached: ~1,400 small rows, and an ingest updates them. */
val GetStackSizesForWorldStep = DatabaseSteps.query<Int, StackSizes>(
    sql = SafeSQL.select(
        """
        SELECT mi.item_id, mi.max_stack_size
        FROM minecraft_items mi
        JOIN world w ON mi.version = w.version
        WHERE w.id = ? AND mi.max_stack_size IS NOT NULL
        """.trimIndent()
    ),
    parameterSetter = { statement, worldId -> statement.setInt(1, worldId) },
    resultMapper = { rs ->
        StackSizes(
            buildMap {
                while (rs.next()) put(rs.getString("item_id"), rs.getInt("max_stack_size"))
            }
        )
    }
)
