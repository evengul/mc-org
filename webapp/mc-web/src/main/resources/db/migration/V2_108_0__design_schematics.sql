-- MCO-455: the .litematic files a design was built from, kept and offered for download.
--
-- A file is stored (`stored_file`, kind LITEMATIC) the moment it is dropped on the design form, so
-- a design that has not been saved yet can already hold it; Save links it here. A stored schematic
-- that no row here points at is a dropped file whose design was never saved, and the next upload
-- sweeps it after a day (DesignSchematics.kt).
--
-- `file_name` is what the uploader called the file, and what the browser saves it as. `variant` is
-- the name of the build-time variant it was dropped for (MCO-463: the 4-module farm is its own
-- download), as the variant was named when the design was saved; null for the base list.
--
-- The file reference RESTRICTs, as idea_image's do: the app deletes the row, then the file (bytes
-- first, then its row). Deleting a design cascades to these rows; the handler reads the file ids
-- first and deletes the files after.

CREATE TABLE idea_litematic (
    id         SERIAL PRIMARY KEY,
    idea_id    INTEGER     NOT NULL REFERENCES ideas (id) ON DELETE CASCADE,
    file_id    UUID        NOT NULL UNIQUE REFERENCES stored_file (id) ON DELETE RESTRICT,
    position   INTEGER     NOT NULL CHECK (position >= 0),
    file_name  TEXT        NOT NULL CHECK (length(file_name) BETWEEN 1 AND 120),
    variant    TEXT        CHECK (length(variant) BETWEEN 1 AND 120),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idea_litematic_idea_idx ON idea_litematic (idea_id, position);

-- Where a design came from (owner, 2026-12-08): one link to the post it was taken from, such as a
-- Discord message. Every design has the field, file or not, and it is separate from the references
-- (videos, docs, related builds). Sharing a design not credited "I did" needs it; saving never does
-- (SharingNeeds.kt). The existing designs are backfilled by hand: no migration guesses which of
-- their references is the source.
--
-- `files_at_source`: the maker offers the .litematic at that link (their own page, a Patreon), so
-- Seam keeps the link and never the file. A file that was already public (a Discord attachment) is
-- re-hosted instead, with the source beside it.
ALTER TABLE ideas
    ADD COLUMN source_url      TEXT CHECK (length(source_url) BETWEEN 1 AND 2000),
    ADD COLUMN files_at_source BOOLEAN NOT NULL DEFAULT FALSE;

-- The upload's sweep: stored schematics no design links, oldest first.
CREATE INDEX stored_file_litematic_created_idx ON stored_file (created_at) WHERE kind = 'LITEMATIC';
