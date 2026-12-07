-- MCO-780: anyone can report a stored file, and a report hides it until the operator decides.
--
-- `stored_file.status` is what every page reads before it offers a file (FileStorage.signedUrl):
--   OFFERED  the file is shown and downloadable
--   HIDDEN   someone reported it; the bytes are kept so a mistaken report costs nothing
--   REMOVED  the operator removed it; the bytes are deleted, the row stays so the feature that
--            linked it can say the file was removed rather than lose track of it
--
-- `file_report.contact` is the only personal data Seam takes from someone who need not have an
-- account. It is optional, never logged, and cleared when the report is resolved (the privacy
-- page says so). The reporter's address is not stored: the rate limit keeps it in memory only.

ALTER TABLE stored_file
    ADD COLUMN status TEXT NOT NULL DEFAULT 'OFFERED' CHECK (status IN ('OFFERED', 'HIDDEN', 'REMOVED'));

CREATE TABLE file_report (
    id               SERIAL PRIMARY KEY,
    stored_file_id   UUID        NOT NULL REFERENCES stored_file (id) ON DELETE CASCADE,
    reason           TEXT        NOT NULL CHECK (reason IN ('NOT_MY_CONSENT', 'PAID_CONTENT', 'HARMFUL', 'OTHER')),
    contact          TEXT        CHECK (char_length(contact) <= 200),
    reporter_user_id INTEGER     REFERENCES users (id) ON DELETE SET NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolution       TEXT        CHECK (resolution IN ('RESTORED', 'REMOVED')),
    resolved_at      TIMESTAMPTZ,
    CHECK ((resolution IS NULL) = (resolved_at IS NULL)),
    -- A resolved report keeps no way to reach the reporter.
    CHECK (resolution IS NULL OR contact IS NULL)
);

CREATE INDEX file_report_open_idx ON file_report (stored_file_id) WHERE resolution IS NULL;
