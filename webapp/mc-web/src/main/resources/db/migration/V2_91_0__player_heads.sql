-- MCO-722: a player's head, drawn from their Minecraft skin, served from our own origin.
--
-- One row per player who has a skin. `skin_url` is the active skin's URL from the player's own
-- Minecraft profile, written at every sign-in. `png` is the finished 64x64 head (face plus hat
-- layer, nearest-neighbour scaled), well under a kilobyte, made lazily the first time it is asked
-- for and kept here rather than on disk: Fly's machine disk is not durable. `head_skin_url` is the
-- skin `png` was made from. Skin URLs are content-addressed, so a head is current exactly when
-- `head_skin_url = skin_url`; nothing is refreshed on a timer.
-- `attempted_at` is the last try that did not produce a head, so a texture host that is down costs
-- one call an hour per player rather than one per page view. A failed try keeps the previous `png`.
CREATE TABLE player_heads (
    uuid          VARCHAR(36) PRIMARY KEY REFERENCES minecraft_profiles (uuid) ON DELETE CASCADE,
    skin_url      TEXT NOT NULL,
    png           BYTEA,
    head_skin_url TEXT,
    attempted_at  TIMESTAMP WITH TIME ZONE
);
