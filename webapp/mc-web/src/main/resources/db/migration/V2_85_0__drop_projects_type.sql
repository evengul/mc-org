-- A project's type (BUILDING, FARMING, …) was asked at creation and read by nothing but the
-- Discord "New project" embed's suffix (MCO-609 audit; removed in MCO-702). The CHECK constraint
-- and idx_projects_type go with the column.
ALTER TABLE projects DROP COLUMN IF EXISTS type;
