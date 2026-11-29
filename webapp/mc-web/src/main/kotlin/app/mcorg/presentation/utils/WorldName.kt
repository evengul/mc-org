package app.mcorg.presentation.utils

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL

/** The world's name, for pages that carry it in a heading or a back link. */
suspend fun getWorldName(worldId: Int): String {
    return DatabaseSteps.query<Int, String?>(
        SafeSQL.select("SELECT name FROM world WHERE id = ?"),
        parameterSetter = { ps, id -> ps.setInt(1, id) },
        resultMapper = {
            if (it.next()) {
                it.getString("name")
            } else {
                null
            }
        }
    ).process(worldId).getOrNull() ?: "World #$worldId"
}
