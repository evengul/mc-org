-- What a mode uses per hour while it runs, beside what it makes (MCO-452).
--
-- A farm can consume as well as produce: the Nano Crop Farm eats bone meal, a tree farm usually
-- does too (MCO-439 finding 15). Every recipe, loot table and trade in the graph states its inputs;
-- a farm was the only source that could not. There are three kinds of input, and this is the
-- middle one:
--
--   build materials  what it costs to construct, including the first stock   idea_item_requirements
--   uses             what it eats per hour while running                    these tables
--   makes            what it produces per hour                              *_production_rates / project_productions
--
-- ## Sibling tables, not a direction column, and never a sign
--
-- A negative rate is out: V2_57_0 made NULL mean "not measured" precisely so that one number never
-- means two things, and a sign would be a third.
--
-- A direction column on the existing tables was the other option, and it is rejected on who reads
-- them. idea_production_rates is read unfiltered by the producer lookups ("which designs make
-- this item?", MCO-294), and project_productions by every supply reader: project_supplied_items
-- (V2_77_0), the roadmap's edges, the planner's farm supply, demand invalidation. Each one would
-- need `AND direction = 'MAKES'`, and the one that missed it would quietly have the Nano Crop Farm
-- supply bone meal. Nothing in Seam plans with uses yet — a farm as a source of demand is a graph
-- change that needs its own mc-engine review — so the tables that hold them are tables no planner
-- reads, which makes that true by construction rather than by every query remembering it.

CREATE TABLE idea_production_uses
(
    mode_id       INT  NOT NULL REFERENCES idea_production_modes (id) ON DELETE CASCADE,
    item_id       TEXT NOT NULL,
    -- Items per hour, or NULL for "uses this, rate not measured". Never 0 for unknown: the same
    -- rule, for the same reason, as idea_production_rates.rate_per_hour.
    rate_per_hour INT  NULL CHECK (rate_per_hour IS NULL OR rate_per_hour >= 0),
    PRIMARY KEY (mode_id, item_id)
);

-- The project side mirrors project_productions (V2_5_2, V2_76_0): copied at import, mode-less
-- (mode_id NULL) unless the farm carries several runtime modes, and a mode-scoped row can only
-- point at a mode of its own project.
--
-- Unlike project_productions, the rate is nullable. project_productions.rate_per_hour is NOT NULL
-- and reads 0 as "rate unknown", a convention V2_57_0 declined to copy for ideas; a new table has
-- no reason to inherit it.
CREATE TABLE project_production_uses
(
    id            SERIAL PRIMARY KEY,
    project_id    INT          NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    mode_id       INT          NULL,
    item_id       TEXT         NOT NULL,
    name          VARCHAR(255) NOT NULL,
    rate_per_hour INT          NULL CHECK (rate_per_hour IS NULL OR rate_per_hour >= 0),
    CONSTRAINT project_production_uses_mode_fk
        FOREIGN KEY (mode_id, project_id) REFERENCES project_production_modes (id, project_id) ON DELETE CASCADE
);

CREATE INDEX project_production_uses_project_id_idx ON project_production_uses (project_id);
CREATE INDEX project_production_uses_mode_id_idx ON project_production_uses (mode_id);

-- At most one row per item in a project's mode-less list, and one per item in each mode.
CREATE UNIQUE INDEX project_production_uses_base_item_idx
    ON project_production_uses (project_id, item_id)
    WHERE mode_id IS NULL;

CREATE UNIQUE INDEX project_production_uses_mode_item_idx
    ON project_production_uses (mode_id, item_id)
    WHERE mode_id IS NOT NULL;
