-- Flyway runs CONCURRENTLY statements outside a transaction, so the build does not block writes.
-- The drop removes an invalid index left by an interrupted build before the next attempt.
DROP INDEX CONCURRENTLY IF EXISTS soknad_owner_status_idx;

CREATE INDEX CONCURRENTLY soknad_owner_status_idx
    ON soknad ((owner ->> 'idType'), (owner ->> 'id'), status)
    WHERE visningstype IN ('0', '1', '2', '3');
