-- Flyway runs CONCURRENTLY statements outside a transaction, so the build does not block writes.
-- Drop the previous index definition (or an invalid index from an interrupted build) before recreating it.
DROP INDEX CONCURRENTLY IF EXISTS soknad_owner_status_idx;

CREATE INDEX CONCURRENTLY soknad_owner_status_idx
    ON soknad ((owner ->> 'idType'), (owner ->> 'id'), status)
    WHERE auth_mode = 'authenticated';
