package app.mcorg.pipeline.project.commonsteps

import app.mcorg.domain.model.project.ProjectListItem
import app.mcorg.domain.model.project.ProjectState
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure

data class GetProjectListStep(val worldId: Int) : Step<Unit, AppFailure.DatabaseError, List<ProjectListItem>> {
    override suspend fun process(input: Unit): Result<AppFailure.DatabaseError, List<ProjectListItem>> {
        return DatabaseSteps.query<Unit, List<ProjectListItem>>(
            sql = SafeSQL.select("""
                SELECT
                  p.id,
                  p.name,
                  p.state,
                  (
                    EXISTS (SELECT 1 FROM resource_gathering_progress g WHERE g.project_id = p.id AND g.collected > 0)
                    OR EXISTS (SELECT 1 FROM action_task st WHERE st.project_id = p.id AND st.completed)
                  ) AS started,
                  p.storage_tracked,
                  COUNT(DISTINCT t.id) FILTER (WHERE t.completed = false) AS tasks_remaining,
                  COUNT(DISTINCT t.id)                                      AS tasks_total,
                  COALESCE(SUM(rg.required), 0)                            AS resources_required,
                  COALESCE(SUM(rgp.collected), 0)                          AS resources_gathered,
                  COUNT(DISTINCT rg.id)                                    AS item_count,
                  (
                    SELECT COUNT(*) FROM project_supplied_items pp
                    WHERE pp.project_id = p.id
                  ) AS produces_count,
                  (
                    SELECT t2.name FROM action_task t2
                    WHERE t2.project_id = p.id AND t2.completed = false
                    ORDER BY t2.position ASC, t2.id ASC
                    LIMIT 1
                  ) AS next_task_name
                FROM projects p
                LEFT JOIN action_task t  ON t.project_id  = p.id
                LEFT JOIN resource_gathering rg ON rg.project_id = p.id
                -- rgp is 1:1 with rg by (project_id, item_id) (rgp is unique on that pair),
                -- so this join adds no fan-out and SUM(rgp.collected) matches the old
                -- SUM(rg.collected) for the normal one-row-per-item case.
                LEFT JOIN resource_gathering_progress rgp
                       ON rgp.project_id = rg.project_id AND rgp.item_id = rg.item_id
                WHERE p.world_id = ?
                GROUP BY p.id
                ORDER BY
                  CASE p.state
                    WHEN 'OPEN'           THEN 1
                    WHEN 'PAUSED'         THEN 2
                    WHEN 'DONE'           THEN 3
                    WHEN 'DECOMMISSIONED' THEN 4
                    WHEN 'SHELVED'        THEN 5
                  END,
                  p.name ASC
            """.trimIndent()),
            parameterSetter = { statement, _ ->
                statement.setInt(1, worldId)
            },
            resultMapper = { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(
                            ProjectListItem(
                                id = resultSet.getInt("id"),
                                name = resultSet.getString("name"),
                                state = ProjectState.valueOf(resultSet.getString("state")),
                                tasksTotal = resultSet.getInt("tasks_total"),
                                tasksDone = resultSet.getInt("tasks_total") - resultSet.getInt("tasks_remaining"),
                                resourcesRequired = resultSet.getInt("resources_required"),
                                resourcesGathered = resultSet.getInt("resources_gathered"),
                                itemCount = resultSet.getInt("item_count"),
                                nextTaskName = resultSet.getString("next_task_name"),
                                producesCount = resultSet.getInt("produces_count"),
                                storageTracked = resultSet.getBoolean("storage_tracked"),
                                started = resultSet.getBoolean("started"),
                            )
                        )
                    }
                }
            }
        ).process(input)
    }
}
