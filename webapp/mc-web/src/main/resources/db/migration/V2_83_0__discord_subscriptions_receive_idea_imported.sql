-- MCO-701: seam-discord renders idea_imported as a new project, and an import publishes nothing
-- else, so a Discord subscription has to receive it. New subscriptions get it from
-- DISCORD_RENDERED_EVENTS; a stored filter is never widened retroactively, so every world
-- connected before this would otherwise never see a project made from a design.
--
-- Only Discord subscriptions whose explicit filter already asks for project_created are touched:
-- an import is a new project, so a channel that wanted new projects wants these too, and one
-- that left project_created out (a hand-narrowed filter from the admin route) did not. ["*"]
-- already matches, and a non-Discord subscriber chose its own list. Inactive rows are included
-- so a reconnect-free reactivation does not come back without it. Idempotent.
UPDATE webhook_subscriptions
SET event_filter = event_filter || '["idea_imported"]'::jsonb
WHERE metadata ? 'discord_channel_id'
  AND jsonb_typeof(event_filter) = 'array'
  AND event_filter @> '["project_created"]'::jsonb
  AND NOT event_filter @> '["idea_imported"]'::jsonb;
