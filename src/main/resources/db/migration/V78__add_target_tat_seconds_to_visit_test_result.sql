-- Copy of the test's TAT (tests.turn_around_seconds) taken when the report was first completed,
-- so it can be compared with actual_tat_seconds even if the test's TAT is edited later. NULL = test had no TAT.
ALTER TABLE visit_test_result
    ADD COLUMN IF NOT EXISTS target_tat_seconds INTEGER;

ALTER TABLE visit_test_result
    ADD CONSTRAINT chk_visit_test_result_target_tat_seconds
    CHECK (target_tat_seconds IS NULL OR (target_tat_seconds >= 0 AND target_tat_seconds <= 3599999));
