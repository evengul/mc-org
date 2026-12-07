-- Air and the other non-material cells are not materials, and a design's list should not hold them
-- (MCO-643).
--
-- Both import doors have dropped them since MCO-305 / MCO-308 (`PlacedBlocks.kt`,
-- NON_MATERIAL_BLOCKS). One design was captured before that and still carries them: idea #3's
-- stored list holds `minecraft:air` x 9,389,854, 99% of its item total, so its row on the designs
-- page read "40 materials · 9,504,768 items" where the build needs 39 and 114,914. The design page
-- listed Air (Block) as its largest material for the same reason.
--
-- Deleting the rows rather than filtering them at every read keeps one rule in one place: the
-- import already never writes them, so after this nothing stored does either.
--
-- The list is NON_MATERIAL_BLOCKS as of this migration. A later addition to that set is the
-- import's business; it does not need a migration unless stored rows turn out to carry it.
DELETE
FROM idea_item_requirements
WHERE item_id IN (
                  'minecraft:air',
                  'minecraft:cave_air',
                  'minecraft:void_air',
                  'minecraft:piston_head',
                  'minecraft:moving_piston',
                  'minecraft:fire',
                  'minecraft:soul_fire',
                  'minecraft:bubble_column',
                  'minecraft:nether_portal',
                  'minecraft:end_portal',
                  'minecraft:end_gateway'
    );
