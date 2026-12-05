-- MCO-367: the project stage is gone. MCO-579 (V2_88_0) stopped reading and writing it and made the
-- column nullable; nothing in the code touches it or project_stage_changes any more.
-- Dropping the column also drops its CHECK constraint; the index goes explicitly first.
DROP INDEX IF EXISTS idx_projects_stage;
ALTER TABLE projects DROP COLUMN IF EXISTS stage;

-- Its own indexes and the FK to projects go with the table.
DROP TABLE IF EXISTS project_stage_changes;
