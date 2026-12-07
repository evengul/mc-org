-- MCO-640: a private design is the draft.
--
-- Drafts were the creation wizard's holding area between its steps. The form is one page since
-- MCO-310, so a save writes the design itself, and a design that is not ready yet is simply private.
-- Production had 0 rows in idea_drafts (2026-10-28), so nothing is migrated out of it.

DROP TABLE idea_drafts;

-- Editing used to turn a design back into a draft and hide it (is_active = FALSE) until the draft
-- was saved again. With the drafts gone, a design hidden that way could never come back.
UPDATE ideas SET is_active = TRUE WHERE NOT is_active;

-- A private design is saved with a name and a category alone. Each of these is a question its
-- author may not have answered yet, and NULL is that state — not a default chosen for them.
-- Existing values are kept as they are: no backfill, nothing cleared.
--   difficulty              — optional, also for sharing (MCO-447)
--   author                  — "Who made it": a name, or Author.Unknown as a deliberate answer
--   minecraft_version_range — "All versions" is an answer; not having chosen is not
-- What a shared design must have is checked in the app (SharingNeeds), not here: making a design
-- private again is how its author gets out of a save that would break that list.
ALTER TABLE ideas ALTER COLUMN difficulty DROP NOT NULL;
ALTER TABLE ideas ALTER COLUMN author DROP NOT NULL;
ALTER TABLE ideas ALTER COLUMN minecraft_version_range DROP NOT NULL;
