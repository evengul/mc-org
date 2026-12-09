-- MCO-249: a player flags a source the planner chose as wrong, and the operator triages it.
--
-- The report is a snapshot taken by the server when it is sent: the plan is re-derived and the
-- node's chosen source, the alternatives with their prices, the project's overrides and the
-- `cost-diagnostics why` breakdown are written down as text. A plan changes with every pin and
-- every re-ingest, so nothing here points back into it; the snapshot is what the player saw.
--
-- `chosen_by` says whether the source was the planner's pick or the player's own pin: a pin the
-- player regrets is not an algorithm error, and triage must be able to tell them apart.
--
-- One open report per player, project and item: a second report on the same line updates the
-- first rather than adding a row. The admin queue groups open reports by (version, item, chosen
-- source), so one bad source met in many builds is one line to triage, with a count.
--
-- `note` is free text a player typed. It is never logged and is cleared when the report is
-- resolved, and a deleted account takes its reports with it (the privacy page says so).

CREATE TABLE source_report (
    id               SERIAL PRIMARY KEY,
    world_id         INTEGER     NOT NULL REFERENCES world (id) ON DELETE CASCADE,
    project_id       INTEGER     REFERENCES projects (id) ON DELETE SET NULL,
    reporter_user_id INTEGER     NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    minecraft_version TEXT       NOT NULL,
    target_item_id   TEXT        NOT NULL,
    item_id          TEXT        NOT NULL,
    item_name        TEXT        NOT NULL,
    kind             TEXT        NOT NULL CHECK (kind IN ('WRONG_SOURCE', 'SHOULD_BE_CRAFTABLE', 'SHOULD_NOT_BE_BLOCKED', 'OTHER')),
    note             TEXT        CHECK (char_length(note) <= 1000),
    node_status      TEXT        NOT NULL,
    chosen_source    TEXT,
    chosen_by        TEXT        NOT NULL CHECK (chosen_by IN ('PLANNER', 'PLAYER')),
    alternatives     TEXT        NOT NULL,
    overrides        TEXT        NOT NULL,
    cost_breakdown   TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at      TIMESTAMPTZ,
    -- A resolved report keeps nothing the player typed.
    CHECK (resolved_at IS NULL OR note IS NULL)
);

CREATE UNIQUE INDEX source_report_open_per_reporter_idx
    ON source_report (reporter_user_id, project_id, item_id)
    WHERE resolved_at IS NULL;

CREATE INDEX source_report_open_group_idx
    ON source_report (minecraft_version, item_id, chosen_source)
    WHERE resolved_at IS NULL;
