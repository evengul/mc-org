-- MCO-736: tasks and gathering are one ordered plan, and the player arranges where gathering sits.
--
-- action_task.position is dense per project (0..n-1) and gives the tasks' written order.
-- projects.gathering_position is the index the Gathering block sits before: the tasks with a
-- smaller position come first, the others after (so it is the number of tasks before the block).
--
-- Existing projects keep today's page, with the tasks opened up: gathering first (0), then the
-- tasks in the order they were written.
ALTER TABLE action_task ADD COLUMN position INTEGER NOT NULL DEFAULT 0;

UPDATE action_task t
SET position = ranked.pos
FROM (
    SELECT id, ROW_NUMBER() OVER (PARTITION BY project_id ORDER BY created_at, id) - 1 AS pos
    FROM action_task
) ranked
WHERE t.id = ranked.id;

ALTER TABLE projects ADD COLUMN gathering_position INTEGER NOT NULL DEFAULT 0;
