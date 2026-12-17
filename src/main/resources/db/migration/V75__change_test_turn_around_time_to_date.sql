-- turn_around_time was added as VARCHAR in V74; it is now a DATE.
-- Values already in ISO format (yyyy-MM-dd) are kept; anything else becomes NULL.
ALTER TABLE tests
    ALTER COLUMN turn_around_time TYPE DATE
    USING (CASE WHEN turn_around_time ~ '^\d{4}-\d{2}-\d{2}$' THEN turn_around_time::date ELSE NULL END);
