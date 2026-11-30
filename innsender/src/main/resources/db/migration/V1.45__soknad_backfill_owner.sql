-- Validation and update share one Flyway transaction. The table lock stops writes between them.
SET LOCAL lock_timeout = '10s';
LOCK TABLE soknad IN SHARE ROW EXCLUSIVE MODE;

DO $$
DECLARE
    invalid_rows bigint;
BEGIN
    SELECT count(*) INTO invalid_rows
    FROM soknad
    WHERE visningstype IS NULL
       OR visningstype NOT IN ('0', '1', '2', '3', '4')
       -- A digital row without an owner gets one from brukerid, which must be an FNR.
       OR (visningstype IN ('0', '1', '2', '3') AND owner IS NULL AND (
           (brukerid ~ '^[0-9]{11}$') IS NOT TRUE
           OR (brukertype IS NOT NULL AND brukertype <> '0')))
       -- Exact object equality also rejects JSON null, other JSON types and extra fields.
       OR (visningstype IN ('0', '1', '2', '3') AND owner IS NOT NULL AND (
           (owner ->> 'id' ~ '^[0-9]{11}$') IS NOT TRUE
           OR owner IS DISTINCT FROM jsonb_build_object('id', owner ->> 'id', 'idType', 'FNR')))
       -- Nologin must have SQL NULL, not JSON null or an owner object.
       OR (visningstype = '4' AND owner IS NOT NULL);

    IF invalid_rows > 0 THEN
        RAISE EXCEPTION 'Owner backfill rejected: invalid_rows=%', invalid_rows;
    END IF;

    UPDATE soknad
    SET owner = jsonb_build_object('id', brukerid, 'idType', 'FNR')
    WHERE visningstype IN ('0', '1', '2', '3') AND owner IS NULL;
END;
$$;
