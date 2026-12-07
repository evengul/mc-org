-- MCO-645 (absorbing MCO-441): a design's images. The first by position is the headpiece, the one
-- the Designs card shows; the rest are its gallery, in the order the owner set.
--
-- Each image is stored twice, both scaled on the server before storage: a page size and a square
-- card size. The original upload is not kept. The page size's dimensions are kept here so the page
-- can reserve the image's space before it loads.
--
-- The files are `stored_file` rows the app deletes (bytes first, then row) after it has removed the
-- image row, so the references RESTRICT rather than CASCADE: a stored_file row can never vanish from
-- under an image that still shows it. Deleting a design cascades to its image rows; the handler reads
-- the file ids first and deletes the files after.
--
-- `position` is unique per design but deferred, so a reorder can rewrite every position in one
-- transaction without passing through a duplicate.

CREATE TABLE idea_image (
    id            SERIAL PRIMARY KEY,
    idea_id       INTEGER     NOT NULL REFERENCES ideas (id) ON DELETE CASCADE,
    position      INTEGER     NOT NULL CHECK (position >= 0),
    page_file_id  UUID        NOT NULL REFERENCES stored_file (id) ON DELETE RESTRICT,
    page_width    INTEGER     NOT NULL CHECK (page_width > 0),
    page_height   INTEGER     NOT NULL CHECK (page_height > 0),
    card_file_id  UUID        NOT NULL REFERENCES stored_file (id) ON DELETE RESTRICT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT idea_image_position_unique UNIQUE (idea_id, position) DEFERRABLE INITIALLY DEFERRED
);
