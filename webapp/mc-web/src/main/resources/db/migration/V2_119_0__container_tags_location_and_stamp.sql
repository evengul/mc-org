-- A tag belongs to a container, not a position (MCO-873).
--
-- The reporter now stamps each tagged container's block entity with its tag id, as it already did
-- for a dropped shulker box, and checks the stamp on every read. A position that is empty, holds
-- another kind of container, or holds another tag's stamp means the tagged container is gone, and
-- the reporter reports `gone`, which deletes the tag. That state is never stored, so the state
-- CHECK is unchanged.

-- Whether the reporter has stamped this tag's container yet. Kept here, not in the reporter, because
-- the reporter remembers nothing across a restart, and because every tag that existed before this
-- migration was read `ok` without ever being stamped: "no stamp means gone" applied to those would
-- delete them all on the first pass after the upgrade. Until a tag is stamped, it can only be gone
-- by an empty position or a different kind of container standing there.
ALTER TABLE container_tags ADD COLUMN stamped BOOLEAN NOT NULL DEFAULT FALSE;

-- Where a tagged shulker box is. One field instead of moved_to, carried_by and carried_in. A box's
-- position is a reported fact, not a claim on that position.
--   placed        standing at (dimension, x, y, z)
--   in_container  inside the container standing at (dimension, x, y, z)
--   carried       on the player in carried_by_*; (dimension, x, y, z) is where it was last set down
--   ender_chest   in that player's ender chest; the same
-- Every other kind of container is always `placed` at its own position.
--
-- carried_by_uuid / carried_by_name stay as the location's player. carried_in is still written
-- alongside location_kind, so the app this migration runs under keeps working until the new one
-- is live. Dropping carried_in is the follow-up, once the mod no longer sends the old shape.
ALTER TABLE container_tags ADD COLUMN location_kind VARCHAR(16) NOT NULL DEFAULT 'placed'
    CHECK (location_kind IN ('placed', 'in_container', 'carried', 'ender_chest'));

UPDATE container_tags
SET location_kind = CASE WHEN carried_in = 'ender_chest' THEN 'ender_chest' ELSE 'carried' END
WHERE state = 'in_transit';

-- Positions are unique only among containers that cannot move. A shulker box inside a tagged chest
-- sits at the chest's position, and two boxes can sit in one chest, so boxes are left out.
ALTER TABLE container_tags DROP CONSTRAINT uq_container_tags_position;
CREATE UNIQUE INDEX uq_container_tags_position
    ON container_tags (world_id, dimension, x, y, z)
    WHERE kind <> 'shulker_box';
