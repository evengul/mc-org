package app.mcorg.pipeline.world.commonsteps

import app.mcorg.domain.model.project.ProjectPhase
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.Step

/** A single project in the Worlds-page hero "active projects" peek. */
data class WorldProjectPeek(
    val id: Int,
    val name: String,
    val phase: ProjectPhase
)

/**
 * Top non-terminal projects for a world's hero peek: building first, then paused,
 * then planned, most-recently-updated within each. Terminal projects (done/shelved/decommissioned) are excluded. Limited to a handful — the hero only shows a glance.
 */
data class GetWorldProjectPeekStep(val limit: Int = 3) : Step<Int, AppFailure.DatabaseError, List<WorldProjectPeek>> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, List<WorldProjectPeek>> {
        return DatabaseSteps.query<Int, List<WorldProjectPeek>>(
            sql = SafeSQL.select(
                """
                SELECT id, name, state, started
                FROM (
                    SELECT p.id, p.name, p.state, p.updated_at,
                        (
                            EXISTS (SELECT 1 FROM resource_gathering_progress g WHERE g.project_id = p.id AND g.collected > 0)
                            OR EXISTS (SELECT 1 FROM action_task st WHERE st.project_id = p.id AND st.completed)
                        ) AS started
                    FROM projects p
                    WHERE p.world_id = ? AND p.state IN ('OPEN', 'PAUSED')
                ) peek
                ORDER BY
                    CASE WHEN state = 'OPEN' AND started THEN 0 WHEN state = 'PAUSED' THEN 1 ELSE 2 END,
                    updated_at DESC
                LIMIT ?
                """.trimIndent()
            ),
            parameterSetter = { statement, worldId ->
                statement.setInt(1, worldId)
                statement.setInt(2, limit)
            },
            resultMapper = { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            WorldProjectPeek(
                                id = resultSet.getInt("id"),
                                name = resultSet.getString("name"),
                                phase = ProjectPhase.of(ProjectState.valueOf(resultSet.getString("state")), resultSet.getBoolean("started"))
                            )
                        )
                    }
                }
            }
        ).process(input)
    }
}
