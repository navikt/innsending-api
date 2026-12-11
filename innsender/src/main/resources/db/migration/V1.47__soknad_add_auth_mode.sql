SET LOCAL lock_timeout = '10s';

ALTER TABLE soknad
    ADD COLUMN auth_mode VARCHAR(32) NOT NULL DEFAULT 'authenticated'
        CHECK (auth_mode IN ('authenticated', 'unauthenticated'));

UPDATE soknad
SET auth_mode = 'unauthenticated',
    visningstype = '0'
WHERE visningstype = '4';
