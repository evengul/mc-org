-- MCO-579: a project's state keeps only what the player alone knows.
--
-- PENDING and ACTIVE become one stored state, OPEN. "Planned" versus "building" is derived from
-- progress (anything collected, or any task done) wherever it is shown, because the stored value
-- only ever said which door the project came in through.
--
-- CANCELLED and ARCHIVED become one state, SHELVED. Nothing is lost: both meant "left off the
-- roadmap", and the transition between them was never more than a label.
--
-- `stage` stops being read or written. The column and project_stage_changes stay for now: dropping
-- them needs the owner's go-ahead (MCO-579, MCO-367). NOT NULL goes so new rows need not carry it.
ALTER TABLE projects DROP CONSTRAINT chk_projects_state;

UPDATE projects SET state = 'OPEN' WHERE state IN ('PENDING', 'ACTIVE');
UPDATE projects SET state = 'SHELVED' WHERE state IN ('CANCELLED', 'ARCHIVED');

ALTER TABLE projects ADD CONSTRAINT chk_projects_state
    CHECK (state IN ('OPEN', 'PAUSED', 'DONE', 'SHELVED', 'DECOMMISSIONED'));
ALTER TABLE projects ALTER COLUMN state SET DEFAULT 'OPEN';

ALTER TABLE projects ALTER COLUMN stage DROP NOT NULL;
