-- TAT is a duration, not a date. Replace tests.turn_around_time (VARCHAR in V74, DATE in V75)
-- with tests.turn_around_seconds (number of seconds). V74 and V75 are left untouched.
-- Any value in the old column is dropped: a date cannot be converted into a duration.
ALTER TABLE tests
    DROP COLUMN IF EXISTS turn_around_time;

ALTER TABLE tests
    ADD COLUMN IF NOT EXISTS turn_around_seconds INTEGER;

-- 3599999 = 999:59:59, the largest value the UI allows. NULL = no TAT.
ALTER TABLE tests
    ADD CONSTRAINT chk_tests_turn_around_seconds
    CHECK (turn_around_seconds IS NULL OR (turn_around_seconds >= 0 AND turn_around_seconds <= 3599999));
