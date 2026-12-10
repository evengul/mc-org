-- A tagged shulker box in its carrier's ender chest keeps counting, and says so (MCO-628).
--
-- An ender chest is per-player storage, reachable only by that player, which is why it was left out
-- of the shared count. A tagged box in one is still real stock on its way to the build, so it counts
-- like a carried box: the state stays 'in_transit', with the player in carried_by. Only where the
-- box is differs, and someone looking for the stock needs to know which: "with Even" sends them to
-- ask Even, "in Even's ender chest" tells them Even has to go and fetch it.
--
-- NULL is on the player, as every in-transit box was until now; 'ender_chest' is in their ender
-- chest. Not tied to the carrier columns: when the carrier deletes their account (V2_81_0) the name
-- goes, and "in someone's ender chest" is still worth saying.
ALTER TABLE container_tags ADD COLUMN carried_in VARCHAR(16);

ALTER TABLE container_tags ADD CONSTRAINT container_tags_carried_in_check
    CHECK (carried_in IS NULL OR (state = 'in_transit' AND carried_in = 'ender_chest'));
