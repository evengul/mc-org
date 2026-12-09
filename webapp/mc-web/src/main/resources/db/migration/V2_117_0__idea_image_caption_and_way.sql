-- MCO-843: what a design image shows, and which way of building it the image belongs to.
--
-- caption: a short line under the image, and its alt text. Null is no caption, which reads as before.
--
-- way_name: the name of one of the design's ways (idea_production_modes.name), or null for "All
-- ways". A name rather than a reference to the mode's id, because the id does not survive a save:
-- replaceIdeaProductionModes deletes and re-inserts every way each time the form is saved (see
-- ImportSelection, which names its mode for the same reason). A reference with ON DELETE SET NULL
-- would put every image back on "All ways" at every Save. The save clears a name no way carries any
-- more, so removing or renaming a way returns its images to "All ways". No length limit of its own:
-- it only ever holds a stored way's name, and those have none.

ALTER TABLE idea_image
    ADD COLUMN caption  TEXT CHECK (char_length(caption) BETWEEN 1 AND 60),
    ADD COLUMN way_name TEXT CHECK (char_length(way_name) > 0);
