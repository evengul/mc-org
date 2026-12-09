-- MCO-651: a produced row can say its yield is unknown, rather than look like a count of one.
--
-- A loot drop the planner can get only under a circumstance (a husk riding a camel husk, a
-- skeleton killing the creeper, lightning) has no per-attempt rate in Mojang's data. It used to be
-- stored with expected_yield NULL and count 1, which is exactly how a recipe that makes one item
-- is stored, so the engine read it as "one per attempt" and a husk out-planned a rabbit for rabbit
-- feet. The flag keeps the two apart; the engine then uses such a source only when nothing with a
-- known yield can make the item.
--
-- Existing rows default to false. ExtractionVersion 13 re-ingests every version, which writes the
-- flag for the rows that need it.
ALTER TABLE resource_source_produced_item ADD COLUMN yield_unknown boolean NOT NULL DEFAULT false;
ALTER TABLE resource_source_produced_tag ADD COLUMN yield_unknown boolean NOT NULL DEFAULT false;
