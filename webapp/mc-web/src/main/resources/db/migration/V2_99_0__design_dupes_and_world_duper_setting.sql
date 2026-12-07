-- MCO-484: a design says what it dupes, and a world can leave dupers out of its farm suggestions.
--
-- Two values each, not one: players tell TNT duping (flying machines, world eaters, tunnel bores)
-- apart from duping other blocks (sand, gravel, rails, carpets).
--
-- On a design, false is "it doesn't dupe this", the default; there is no third "not said" answer,
-- so a design nobody has marked is never filtered out.
ALTER TABLE ideas
    ADD COLUMN dupes_tnt    BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN dupes_blocks BOOLEAN NOT NULL DEFAULT FALSE;

-- On a world, true is "suggest these": both kinds are suggested until the world unticks one. It
-- changes farm suggestions only. The Designs page belongs to no world, and import is never refused.
ALTER TABLE world
    ADD COLUMN suggest_tnt_dupers   BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN suggest_block_dupers BOOLEAN NOT NULL DEFAULT TRUE;
