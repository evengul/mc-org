-- Every bearer token has a lifetime (MCO-273, MCO-556).
--
-- api_token has had an expires_at column since V2_47_0, but every mint passed NULL ("never"), and
-- reporter_token had none at all. A leaked config.json, a demoted admin's copy of a reporter token,
-- or mod traffic recorded today and decrypted later (the mod's JRE does classical key exchange
-- until JDK 27) stayed valid until somebody revoked it by hand.
--
-- From here both kinds expire 90 days after their last use (ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS).
-- Use slides the window, so an active install never notices.
--
-- BACKFILL: every existing token gets 90 days from this migration rather than from its
-- last_used_at. Anchoring on last use would sign out, at deploy time, every install that has been
-- idle for a quarter, with no warning in world settings first. One more quarter for those is the
-- cheaper mistake; after it, the sliding rule is the only rule.
--
-- NOT NULL afterwards: "NULL = never expires" was the hole, so the schema no longer has a way to
-- say it. Both tables are small (one row per linked install / connected server), so the full-table
-- UPDATE and the SET NOT NULL scan are momentary.
--
-- DEPLOY WINDOW: prod.yml migrates before it builds and releases the image, so for a few minutes
-- the previous build runs against this schema.
--   * reporter_token: the old mint leaves expires_at out, so the DEFAULT below fills it and minting
--     keeps working. The application never relies on the DEFAULT (it binds the lifetime itself).
--   * api_token: the old mint binds NULL explicitly, which no DEFAULT can catch. A player who
--     finishes linking inside the window gets "Could not mint token" and links again. Accepted:
--     deferring NOT NULL to a second migration would leave the same player with a token the new
--     lookup rejects instead, which is the same re-link, later and less visibly.

ALTER TABLE reporter_token
    ADD COLUMN expires_at TIMESTAMP WITH TIME ZONE DEFAULT (CURRENT_TIMESTAMP + INTERVAL '90 days');
UPDATE reporter_token SET expires_at = CURRENT_TIMESTAMP + INTERVAL '90 days';
ALTER TABLE reporter_token ALTER COLUMN expires_at SET NOT NULL;

UPDATE api_token SET expires_at = CURRENT_TIMESTAMP + INTERVAL '90 days' WHERE expires_at IS NULL;
ALTER TABLE api_token ALTER COLUMN expires_at SET NOT NULL;
