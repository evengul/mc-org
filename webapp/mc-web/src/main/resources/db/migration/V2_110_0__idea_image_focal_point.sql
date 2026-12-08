-- MCO-782: where a design image stays in view when it is cut to fit. A percentage down the image,
-- 0 the top edge and 100 the bottom, in the sense of CSS `object-position`: the image's focal_y %
-- line sits on the box's focal_y % line. The phone band on the design page positions the page size
-- with it, and the card size is cut again from the page size when it changes.
--
-- Null is "no point chosen": the middle, which is what every image showed before this column.
-- Across is not stored; the middle is kept that way.

ALTER TABLE idea_image
    ADD COLUMN focal_y SMALLINT CHECK (focal_y BETWEEN 0 AND 100);
