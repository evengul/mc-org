-- MCO-701: seam-discord renders idea_imported as a new project, and an import publishes nothing
-- else, so a Discord subscription has to receive it. New subscriptions get it from
-- DISCORD_RENDERED_EVENTS; a stored filter is never widened retroactively, so every world
-- connected before this would otherwise never see a project made from a design.
--
-- Only explicit filters on Discord subscriptions are touched: ["*"] already matches, and a
-- non-Discord subscriber chose its own list. Inactive rows are included so a reconnect-free
-- reactivation does not come back without it. Idempotent.
UPDATE webhook_subscriptions
SET event_filter = event_filter || '["idea_imported"]'::jsonb
WHERE metadata ? 'discord_channel_id'
  AND jsonb_typeof(event_filter) = 'array'
  AND NOT event_filter @> '["*"]'::jsonb
  AND NOT event_filter @> '["idea_imported"]'::jsonb;
