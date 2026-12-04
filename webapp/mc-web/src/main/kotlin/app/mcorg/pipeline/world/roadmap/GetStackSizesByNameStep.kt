package app.mcorg.pipeline.world.roadmap

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.minecraft.StackSizes

/**
 * A world's stack sizes keyed by item *display name*, for the roadmap (MCO-726, Q5).
 *
 * The roadmap's edges and rows carry an item's name (`project_demand.item_name`, the same text as
 * `minecraft_items.item_name`) and not its id, so a figure for one item is looked up by name. An
 * item the version does not know is absent, and [StackSizes.of] then gives a plain count rather than
 * a guess at 64. Not cached: ~1,400 small rows, and an ingest updates them.
 */
val GetStackSizesByNameStep = DatabaseSteps.query<Int, StackSizes>(
    sql = SafeSQL.select(
        """
        SELECT mi.item_name, mi.max_stack_size
        FROM minecraft_items mi
        JOIN world w ON mi.version = w.version
        WHERE w.id = ? AND mi.max_stack_size IS NOT NULL
        """.trimIndent()
    ),
    parameterSetter = { statement, worldId -> statement.setInt(1, worldId) },
    resultMapper = { rs ->
        StackSizes(
            buildMap {
                while (rs.next()) put(rs.getString("item_name"), rs.getInt("max_stack_size"))
            }
        )
    }
)
