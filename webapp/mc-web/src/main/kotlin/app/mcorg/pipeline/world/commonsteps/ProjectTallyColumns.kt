package app.mcorg.pipeline.world.commonsteps

/**
 * The SELECT columns filling [app.mcorg.domain.model.world.WorldProjectTally] — one count
 * per lifecycle state a project can be on the board in. SHELVED and DECOMMISSIONED are
 * deliberately absent: they are shelved, and the Worlds page presents the tally as parts
 * that sum to a whole.
 *
 * [projects] is the alias the caller joined the `projects` table under (a literal in the
 * query's own source, never user input). Counts are DISTINCT so the numbers survive a
 * query that fans out over a second join.
 */
fun projectTallyColumns(projects: String): String = """
    COUNT(DISTINCT CASE WHEN $projects.state = 'OPEN' AND (
        EXISTS (SELECT 1 FROM resource_gathering_progress g WHERE g.project_id = $projects.id AND g.collected > 0)
        OR EXISTS (SELECT 1 FROM action_task st WHERE st.project_id = $projects.id AND st.completed)
    ) THEN $projects.id END) as active_projects,
    COUNT(DISTINCT CASE WHEN $projects.state = 'OPEN' AND NOT (
        EXISTS (SELECT 1 FROM resource_gathering_progress g WHERE g.project_id = $projects.id AND g.collected > 0)
        OR EXISTS (SELECT 1 FROM action_task st WHERE st.project_id = $projects.id AND st.completed)
    ) THEN $projects.id END) as pending_projects,
    COUNT(DISTINCT CASE WHEN $projects.state = 'PAUSED' THEN $projects.id END) as paused_projects,
    COUNT(DISTINCT CASE WHEN $projects.state = 'DONE' THEN $projects.id END) as done_projects
""".trimIndent()
