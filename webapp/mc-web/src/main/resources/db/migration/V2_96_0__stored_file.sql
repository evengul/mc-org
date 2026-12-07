-- MCO-776: one row per file a user uploaded. The bytes live in object storage (R2 in production,
-- Garage elsewhere) under a key derived from `id`; see documentation/file-storage.md.
--
-- Features link to a file from their own tables (a design's image, its .litematic files) rather
-- than this table pointing at them, so a takedown or a cleanup finds every file without knowing
-- which feature put it there.
--
-- `owner_id` is SET NULL rather than CASCADE: deleting a row here must also delete the bytes, which
-- only the app can do, so a removed account leaves its files for the app to find and clean up.

CREATE TABLE stored_file (
    id            UUID PRIMARY KEY,
    owner_id      INTEGER REFERENCES users (id) ON DELETE SET NULL,
    kind          TEXT        NOT NULL CHECK (kind IN ('IMAGE', 'LITEMATIC')),
    content_type  TEXT        NOT NULL,
    size_bytes    BIGINT      NOT NULL CHECK (size_bytes > 0),
    sha256        TEXT        NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX stored_file_owner_idx ON stored_file (owner_id);
