-- Actual turn around time of a test in a visit: seconds from sample collected to report completed.
-- Written once, when the report status first becomes Completed. NULL = not completed yet (or no sample time).
ALTER TABLE visit_test_result
    ADD COLUMN IF NOT EXISTS actual_tat_seconds INTEGER;

ALTER TABLE visit_test_result
    ADD CONSTRAINT chk_visit_test_result_actual_tat_seconds
    CHECK (actual_tat_seconds IS NULL OR actual_tat_seconds >= 0);
