-- CPU-bound query: bcrypt-style hash work scales linearly with worker count.
-- Doesn't read user data, doesn't touch user tables. Safe baseline.
SELECT count(*) FROM (
    SELECT md5(g::text || repeat('x', 64)) AS h
    FROM generate_series(1, 100000) g
) t
