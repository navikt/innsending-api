UPDATE soknad
SET owner = jsonb_build_object('id', brukerid, 'idType', 'FNR')
WHERE visningstype IN ('0', '1', '2', '3') AND owner IS NULL;
