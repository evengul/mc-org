package app.mcorg.pipeline.project.commonsteps

import app.mcorg.domain.model.project.Project
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.project.extractors.toProject

object GetProjectByIdStep : Step<Int, AppFailure.DatabaseError, Project> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Project> {
        val projectStep = DatabaseSteps.query<Int, Project?>(
            sql = SafeSQL.select("""
                SELECT 
                    p.id,
                    p.world_id,
                    p.name,
                    p.description,
                    p.state,
                    p.gathering_position,
                    p.ready_dismissed_signature,
                    (
                      EXISTS (SELECT 1 FROM resource_gathering_progress g WHERE g.project_id = p.id AND g.collected > 0)
                      OR EXISTS (SELECT 1 FROM action_task st WHERE st.project_id = p.id AND st.completed)
                    ) AS started,
                    p.location_x,
                    p.location_y,
                    p.location_z,
                    p.location_dimension,
                    p.created_at,
                    p.updated_at,
                    p.decommission_reason,
                    p.decommissioned_at,
                    p.completed_at,
                    p.project_idea_id,
                    i.name as idea_name,
                    i.visibility as idea_visibility,
                    i.created_by as idea_created_by,
                    i.is_active as idea_is_active,
                    EXISTS (SELECT 1 FROM idea_shares s WHERE s.idea_id = i.id AND s.world_id = p.world_id) AS idea_shared_with_world,
                    COALESCE(task_stats.tasks_total, 0) as tasks_total,
                    COALESCE(task_stats.tasks_completed, 0) as tasks_completed
                FROM projects p
                LEFT JOIN ideas i ON p.project_idea_id = i.id
                LEFT JOIN (
                    SELECT 
                        t.project_id,
                        COUNT(t.id) as tasks_total,
                        COUNT(ct.id) as tasks_completed
                    FROM action_task t
                    LEFT JOIN (
                        SELECT t2.id
                        FROM action_task t2
                        GROUP BY t2.id
                        HAVING COUNT(*) = SUM(
                            CASE
                                WHEN t2.completed = TRUE THEN 1
                                ELSE 0
                            END
                        )
                    ) ct ON t.id = ct.id
                    GROUP BY t.project_id
                ) task_stats ON p.id = task_stats.project_id
                WHERE p.id = ?
            """.trimIndent()),
            parameterSetter = { statement, projectId ->
                statement.setInt(1, projectId)
            },
            resultMapper = { resultSet ->
                if (resultSet.next()) {
                    resultSet.toProject()
                } else {
                    null
                }
            }
        )

        return when (val projectResult = projectStep.process(input)) {
            is Result.Success -> {
                val project = projectResult.getOrNull()
                if (project != null) {
                    Result.success(project)
                } else {
                    Result.failure(AppFailure.DatabaseError.NotFound)
                }
            }
            is Result.Failure -> projectResult
        }
    }
}
