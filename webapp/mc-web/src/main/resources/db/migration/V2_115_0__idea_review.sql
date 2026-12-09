-- MCO-311: an author without the reviewer role submits a design for review instead of meeting a
-- dead end. PRIVATE --submit--> PENDING_REVIEW --approve--> PUBLIC, or --send back (reason)-->
-- PRIVATE, or --withdraw--> PRIVATE.
--
-- PENDING_REVIEW is a rung of the visibility ladder: everything PRIVATE reaches (the creator, the
-- worlds it is shared with), plus every reviewer. Not on the hub.
ALTER TABLE ideas DROP CONSTRAINT ideas_visibility_check;
ALTER TABLE ideas ADD CONSTRAINT ideas_visibility_check
    CHECK (visibility IN ('PRIVATE', 'PENDING_REVIEW', 'PUBLIC'));

-- One row per submission. The open one (decided_at IS NULL) is the design's place in the queue;
-- the decided ones are its history: the reason an author reads after a send-back, and how many
-- times a design has been sent back before. A design waiting for review has exactly one open row,
-- and a design with an open row is waiting: the pipelines change both in one transaction.
CREATE TABLE idea_reviews (
    id           SERIAL PRIMARY KEY,
    idea_id      INTEGER     NOT NULL REFERENCES ideas (id) ON DELETE CASCADE,
    submitted_by INTEGER     REFERENCES users (id) ON DELETE SET NULL,
    submitted_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_by   INTEGER     REFERENCES users (id) ON DELETE SET NULL,
    decided_at   TIMESTAMPTZ,
    decision     TEXT,
    -- What the author reads on the design's page after a send-back. Required for one.
    reason       TEXT,
    CONSTRAINT idea_reviews_decision_check
        CHECK (decision IN ('APPROVED', 'SENT_BACK', 'WITHDRAWN')),
    CONSTRAINT idea_reviews_decided_together
        CHECK ((decision IS NULL) = (decided_at IS NULL)),
    CONSTRAINT idea_reviews_sent_back_has_reason
        CHECK (decision IS DISTINCT FROM 'SENT_BACK' OR (reason IS NOT NULL AND btrim(reason) <> ''))
);

CREATE UNIQUE INDEX idx_idea_reviews_one_open ON idea_reviews (idea_id) WHERE decided_at IS NULL;
CREATE INDEX idx_idea_reviews_idea ON idea_reviews (idea_id, submitted_at DESC);
