-- MCO-435: review the seven pre-emptive indexes in section 3 of V2_58_0 against the delete paths
-- and queries that actually exist, and drop the ones nothing uses.
--
-- Two went with their tables before this review:
--   idx_user_project_view_preference_project  (table dropped in V2_82_0)
--   idx_idea_drafts_source_idea_id            (table dropped in V2_94_0)
--
-- Kept, each behind a foreign key whose parent the app deletes:
--   idx_projects_project_idea_id      projects.project_idea_id -> ideas ON DELETE SET NULL
--                                     (DeleteIdeaPipeline)
--   idx_global_user_roles_granted_by  granted_by -> users ON DELETE SET NULL (DeleteAccountPipeline)
--   idx_device_code_user_id           user_id -> users ON DELETE CASCADE (DeleteAccountPipeline)
--   idx_minecraft_tag_item_item       see the COMMENT below

-- ---------------------------------------------------------------------------------------------
-- Dropped: idx_resource_gathering_item_id
-- ---------------------------------------------------------------------------------------------
-- V2_58_0 filed this under "foreign keys whose referencing side is unindexed", but
-- resource_gathering.item_id is not a foreign key; it is a Minecraft id string. Every read that
-- filters or joins on it also pins project_id (SetProgressByItemStep, GetFarmSupplyEdgesStep,
-- RestoreResourceGatheringItemPipeline, the progress joins), which idx_item_task_project_id
-- serves. So the index has no cascade and no item-leading query behind it, and it still costs a
-- write on every insert into this user-written table. It also makes the item_id UPDATE in
-- SwapResourceGatheringVariantPipeline a non-HOT update.
DROP INDEX IF EXISTS idx_resource_gathering_item_id;

-- ---------------------------------------------------------------------------------------------
-- Kept, with the record corrected: idx_minecraft_tag_item_item
-- ---------------------------------------------------------------------------------------------
-- V2_58_0's comment says nothing reads minecraft_tag_item item-first and that "the FK cascade is
-- tag-side too". That is wrong: the table has a second foreign key,
-- (version, item) -> minecraft_items ON DELETE CASCADE (V2_24_1), and every ingest runs
-- StoreServerDataSteps' item retirement, `DELETE FROM minecraft_items WHERE version = ? AND
-- item_id <> ALL (?)`. Each retired item fires the RI trigger, which looks this table up by
-- (version, item). Without this index the lookup scans every tag row of that version.
--
-- Measured locally with all 32 versions ingested (29,176 rows), deleting 26.3.0's whole catalog
-- (1,834 items, the worst case) inside a rolled-back transaction: this FK's trigger takes 14 ms
-- with the index and 360-420 ms without it. Normal retirement is zero to a few items, so the
-- day-to-day difference is about 0.2 ms per retired item. The index is 736 kB and grows only
-- when an ingest adds tag memberships (a new version, or a re-ingest whose JAR changed); the tag
-- insert is ON CONFLICT DO NOTHING, so an unchanged re-ingest writes nothing. Both the benefit
-- and the cost are small. It is kept because it is a foreign key's referencing side.
COMMENT ON INDEX idx_minecraft_tag_item_item IS
    'Serves the RI lookup of FK (version, item) -> minecraft_items ON DELETE CASCADE, which the ingest''s item retirement fires (MCO-435). No item-first query reads it.';
