-- MCO-706: each catalog id's default stack size, and whether it is an item at all, from Mojang's
-- data generator (registries.json, and items.json or the per-item component reports).
--
-- Both are NULL until a version is re-ingested (ExtractionVersion 10 triggers that once per
-- version). NULL is_item means "not yet known", so readers filter with `is_item IS NOT FALSE`
-- and a version that has not been re-ingested yet keeps every id it had.
--
-- After a re-ingest, is_item is FALSE for lang-derived ids with no item form (wall signs, crop
-- blocks, candle cakes) and for synthetic ids, and max_stack_size is NULL exactly where is_item
-- is not TRUE. A stack size is never defaulted to 64.
ALTER TABLE minecraft_items
    ADD COLUMN max_stack_size SMALLINT NULL CHECK (max_stack_size BETWEEN 1 AND 99),
    ADD COLUMN is_item BOOLEAN NULL,
    ADD CONSTRAINT minecraft_items_stack_size_only_on_items
        CHECK (max_stack_size IS NULL OR is_item IS TRUE);
