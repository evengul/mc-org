-- MCO-816: a logged count invalidates a project's stored demand only when the derivation reads it.
--
-- The derivation nets a target's count from what it asks for, and reads no other count: it joins
-- resource_gathering_progress to the project's non-ignored resource_gathering rows
-- (GetAllResourceGatheringItemsStep) and nothing else. Most of a plan's lines are engine-derived,
-- though — the stone under a furnace, the sand under glass — and every press of their counters,
-- every mod sync that carried one, nulled the fingerprint anyway. The project page then rewrote
-- the identical rows, and a roadmap opened in between re-derived the project for nothing.
--
-- So the progress table gets its own trigger function, which invalidates only when the row is a
-- target's. What makes a line a target or stops it being one (adding, ignoring or deleting a
-- resource_gathering row) is still caught by that table's own trigger, and the derivation that
-- follows reads whatever count is already there.
--
-- The invalidation itself is V2_74_0's, unchanged: null the fingerprint, bump the generation.
CREATE FUNCTION invalidate_project_demand_for_target_progress() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'UPDATE' AND (to_jsonb(OLD) - TG_ARGV) = (to_jsonb(NEW) - TG_ARGV) THEN
        RETURN NULL;
    END IF;
    IF TG_OP IN ('UPDATE', 'DELETE') AND EXISTS (
        SELECT 1 FROM resource_gathering rg
        WHERE rg.project_id = OLD.project_id AND rg.item_id = OLD.item_id AND NOT rg.ignored
    ) THEN
        INSERT INTO project_demand_state (project_id, fingerprint, derived_at, generation)
        SELECT p.id, NULL, NULL, 1 FROM projects p WHERE p.id = OLD.project_id
        ON CONFLICT (project_id) DO UPDATE
            SET fingerprint = NULL, generation = project_demand_state.generation + 1;
    END IF;
    IF (TG_OP = 'INSERT' OR (TG_OP = 'UPDATE' AND (NEW.project_id, NEW.item_id) <> (OLD.project_id, OLD.item_id)))
        AND EXISTS (
            SELECT 1 FROM resource_gathering rg
            WHERE rg.project_id = NEW.project_id AND rg.item_id = NEW.item_id AND NOT rg.ignored
        ) THEN
        INSERT INTO project_demand_state (project_id, fingerprint, derived_at, generation)
        SELECT p.id, NULL, NULL, 1 FROM projects p WHERE p.id = NEW.project_id
        ON CONFLICT (project_id) DO UPDATE
            SET fingerprint = NULL, generation = project_demand_state.generation + 1;
    END IF;
    RETURN NULL;
END;
$$;

DROP TRIGGER resource_gathering_progress_invalidates_demand ON resource_gathering_progress;

CREATE TRIGGER resource_gathering_progress_invalidates_demand
    AFTER INSERT OR UPDATE OR DELETE ON resource_gathering_progress
    FOR EACH ROW EXECUTE FUNCTION invalidate_project_demand_for_target_progress('created_at', 'updated_at', 'progress_source');
