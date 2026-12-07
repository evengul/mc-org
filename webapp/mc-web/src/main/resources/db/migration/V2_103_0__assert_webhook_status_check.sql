-- MCO-433: prove that V2_59's constraint swap actually happened, everywhere this runs.
--
-- V2_59 replaced the status CHECK with `DROP CONSTRAINT IF EXISTS webhook_deliveries_status_check`,
-- relying on the name Postgres generated for V2_43's inline CHECK. In a database where that
-- constraint carried another name, the drop was a silent no-op: the old CHECK (no 'IN_FLIGHT')
-- stayed beside the new one, every claim UPDATE violated it, and webhook delivery stopped with
-- nothing to show for it but an ERROR log line per poll.
--
-- Nothing is changed here. The block fails the migration, naming what it found, unless the table
-- has exactly one CHECK constraint that mentions `status`, it is the one V2_59 added, and it allows
-- 'IN_FLIGHT'. Verified on a Flyway-built database 2026-12-07; this extends the check to every
-- existing environment the next time it migrates.
DO $$
DECLARE
    found TEXT;
BEGIN
    SELECT string_agg(conname || ' = ' || pg_get_constraintdef(oid), '; ' ORDER BY conname)
    INTO found
    FROM pg_constraint
    WHERE conrelid = 'webhook_deliveries'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%status%';

    IF found IS NULL
        OR found NOT LIKE 'webhook_deliveries_status_check = %'
        OR found LIKE '%; %'
        OR found NOT LIKE '%IN_FLIGHT%' THEN
        RAISE EXCEPTION 'webhook_deliveries status CHECK is not the one V2_59 added (MCO-433). Found: %',
            coalesce(found, 'none');
    END IF;
END $$;
