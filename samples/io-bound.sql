-- IO/index-bound: scans system catalog (always present, no schema setup needed).
-- Lighter on CPU than samples/cpu-bound.sql. Will require more parallel sessions
-- to drive ACU up.
SELECT relname, count(*) AS attrs
FROM pg_class c
JOIN pg_attribute a ON a.attrelid = c.oid
WHERE c.relkind IN ('r', 'i')
GROUP BY relname
ORDER BY attrs DESC
LIMIT 1000
