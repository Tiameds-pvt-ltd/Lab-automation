-- Optional fields on tests: abbreviation of the test name and turn around time.
-- Both nullable, so existing rows and existing API clients are unaffected.
ALTER TABLE tests
    ADD COLUMN IF NOT EXISTS test_name_abbr VARCHAR(50);

ALTER TABLE tests
    ADD COLUMN IF NOT EXISTS turn_around_time VARCHAR(100);
