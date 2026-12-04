-- "It makes nothing" on the roadmap's DONE panel (MCO-727): the player's answer for a finished
-- project that declares no production. Seam cannot tell a farm from a build, so it asks once and
-- keeps the answer; the row then reads "makes nothing" and stops offering both actions.
ALTER TABLE projects ADD COLUMN makes_nothing BOOLEAN NOT NULL DEFAULT FALSE;
