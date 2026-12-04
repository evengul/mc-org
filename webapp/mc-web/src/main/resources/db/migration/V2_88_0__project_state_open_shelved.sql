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

-- V2_78_0's trigger clears a gather-instead decision whenever a project's new state is not one of the
-- three unfinished ones. Left as it was, the UPDATE below (PENDING/ACTIVE -> OPEN) would wipe every
-- decision, and so would every later move into OPEN (Resume, Take off the shelf). OPEN and PAUSED are
-- the unfinished states now.
CREATE OR REPLACE FUNCTION clear_gather_instead_when_finished() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF NEW.state NOT IN ('OPEN', 'PAUSED') THEN
        DELETE FROM project_gather_instead WHERE project_id = NEW.id;
    END IF;
    RETURN NULL;
END;
$$;

UPDATE projects SET state = 'OPEN' WHERE state IN ('PENDING', 'ACTIVE');
UPDATE projects SET state = 'SHELVED' WHERE state IN ('CANCELLED', 'ARCHIVED');

ALTER TABLE projects ADD CONSTRAINT chk_projects_state
    CHECK (state IN ('OPEN', 'PAUSED', 'DONE', 'SHELVED', 'DECOMMISSIONED'));
ALTER TABLE projects ALTER COLUMN state SET DEFAULT 'OPEN';

ALTER TABLE projects ALTER COLUMN stage DROP NOT NULL;
