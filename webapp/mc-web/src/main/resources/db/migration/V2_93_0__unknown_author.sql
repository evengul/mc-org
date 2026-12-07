-- MCO-453: an unknown author is a state (Author.Unknown), not the word "Unknown" typed as a name.
--
-- Credits that were typed in place of a name become that state:
--   "Unknown"                          — measured on 4 of production's 12 designs (2026-12-04)
--   "Unknown (credited to acaciachan)" — acaciachan posted the design rather than made it; its
--                                        reference link (the video) stays as it is
--   "someone else"                     — a sentence, not a name; it would read "by someone else"
-- Drafts get the same treatment, so editing one does not bring the string back.

UPDATE ideas
SET author = '{"type": "app.mcorg.domain.model.idea.Author.Unknown"}'::jsonb
WHERE author->>'type' = 'app.mcorg.domain.model.idea.Author.SingleAuthor'
  AND (
      lower(btrim(author->>'name')) IN ('unknown', 'someone else')
      OR lower(btrim(author->>'name')) LIKE 'unknown (%'
  );

UPDATE idea_drafts
SET data = jsonb_set(data, '{author}', '{"type": "app.mcorg.domain.model.idea.Author.Unknown"}'::jsonb)
WHERE data->'author'->>'type' = 'app.mcorg.domain.model.idea.Author.SingleAuthor'
  AND (
      lower(btrim(data->'author'->>'name')) IN ('unknown', 'someone else')
      OR lower(btrim(data->'author'->>'name')) LIKE 'unknown (%'
  );
