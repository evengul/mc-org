-- MCO-838: the design's source post also offers a world download. Seam only says so beside the
-- Source link; it never stores the download (a .zip can hold anything, and they run to hundreds of MB).
ALTER TABLE ideas
    ADD COLUMN world_download_at_source BOOLEAN NOT NULL DEFAULT FALSE;
