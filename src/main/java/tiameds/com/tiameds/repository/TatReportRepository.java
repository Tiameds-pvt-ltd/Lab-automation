package tiameds.com.tiameds.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import tiameds.com.tiameds.entity.VisitTestResult;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * Read-only queries for the super admin "TAT by lab" grid. Only reads visit_test_result.actual_tat_seconds /
 * target_tat_seconds, which are written once when a test's report first becomes Completed.
 *
 * A row counts when it has an actual TAT, its visit is not cancelled and the test result is not cancelled.
 * The date range is on visit_test_result.created_at, the same column the other dashboard queries use.
 * "Within TAT" / "delayed" compare the actual time with the target TAT copied onto the row at completion
 * (rows whose test had no TAT at that time are in neither bucket).
 */
public interface TatReportRepository extends Repository<VisitTestResult, Long> {

    String BASE_JOIN =
            "FROM visit_test_result vtr " +
            "JOIN patient_visits pv ON pv.visit_id = vtr.visit_id " +
            "JOIN lab_visit lv ON lv.visit_id = pv.visit_id ";

    String FILTER =
            "WHERE lv.lab_id IN (:labIds) " +
            "AND vtr.actual_tat_seconds IS NOT NULL " +
            "AND vtr.created_at BETWEEN :startDate AND :endDate " +
            "AND LOWER(pv.visit_status) <> 'cancelled' " +
            "AND LOWER(COALESCE(vtr.test_status, 'active')) <> 'cancelled' ";

    String WITHIN_TAT =
            "COUNT(*) FILTER (WHERE vtr.target_tat_seconds IS NOT NULL AND vtr.actual_tat_seconds <= vtr.target_tat_seconds)";
    String DELAYED =
            "COUNT(*) FILTER (WHERE vtr.target_tat_seconds IS NOT NULL AND vtr.actual_tat_seconds > vtr.target_tat_seconds)";

    // One row per (lab, test), ordered so pages are stable.
    @Query(value =
            "SELECT lv.lab_id AS labId, l.name AS labName, t.test_id AS testId, t.name AS testName, " +
            "t.test_code AS testCode, t.turn_around_seconds AS turnAroundSeconds, " +
            "COUNT(*) AS completedCount, " +
            "ROUND(AVG(vtr.actual_tat_seconds))::bigint AS avgTimeTakenSeconds, " +
            "MIN(vtr.actual_tat_seconds)::bigint AS minTimeTakenSeconds, " +
            "MAX(vtr.actual_tat_seconds)::bigint AS maxTimeTakenSeconds, " +
            WITHIN_TAT + " AS withinTatCount, " +
            DELAYED + " AS delayedCount " +
            BASE_JOIN +
            "JOIN labs l ON l.lab_id = lv.lab_id " +
            "JOIN tests t ON t.test_id = vtr.test_id " +
            FILTER +
            "GROUP BY lv.lab_id, l.name, t.test_id, t.name, t.test_code, t.turn_around_seconds " +
            "ORDER BY l.name, lv.lab_id, t.name, t.test_id " +
            "LIMIT :limit OFFSET :offset",
            nativeQuery = true)
    List<TestTatRow> findTestTatRows(@Param("labIds") Collection<Long> labIds,
                                     @Param("startDate") LocalDateTime startDate,
                                     @Param("endDate") LocalDateTime endDate,
                                     @Param("limit") int limit,
                                     @Param("offset") long offset);

    @Query(value =
            "SELECT COUNT(*) FROM (SELECT 1 " + BASE_JOIN + FILTER +
            "GROUP BY lv.lab_id, vtr.test_id) grouped",
            nativeQuery = true)
    long countTestTatRows(@Param("labIds") Collection<Long> labIds,
                          @Param("startDate") LocalDateTime startDate,
                          @Param("endDate") LocalDateTime endDate);

    // One row per lab (labs without completed tests included, with zero counts and a null average).
    @Query(value =
            "SELECT l.lab_id AS labId, l.name AS labName, " +
            "COALESCE(a.completedCount, 0) AS completedCount, " +
            "a.avgTimeTakenSeconds AS avgTimeTakenSeconds, " +
            "COALESCE(a.withinTatCount, 0) AS withinTatCount, " +
            "COALESCE(a.delayedCount, 0) AS delayedCount " +
            "FROM labs l " +
            "LEFT JOIN (SELECT lv.lab_id AS lab_id, COUNT(*) AS completedCount, " +
            "  ROUND(AVG(vtr.actual_tat_seconds))::bigint AS avgTimeTakenSeconds, " +
            "  " + WITHIN_TAT + " AS withinTatCount, " +
            "  " + DELAYED + " AS delayedCount " +
            "  " + BASE_JOIN + FILTER +
            "  GROUP BY lv.lab_id) a ON a.lab_id = l.lab_id " +
            "WHERE l.lab_id IN (:labIds) " +
            "ORDER BY l.name, l.lab_id",
            nativeQuery = true)
    List<LabTatSummary> findLabTatSummaries(@Param("labIds") Collection<Long> labIds,
                                            @Param("startDate") LocalDateTime startDate,
                                            @Param("endDate") LocalDateTime endDate);

    interface TestTatRow {
        Long getLabId();
        String getLabName();
        Long getTestId();
        String getTestName();
        String getTestCode();
        Integer getTurnAroundSeconds();
        Long getCompletedCount();
        Long getAvgTimeTakenSeconds();
        Long getMinTimeTakenSeconds();
        Long getMaxTimeTakenSeconds();
        Long getWithinTatCount();
        Long getDelayedCount();
    }

    interface LabTatSummary {
        Long getLabId();
        String getLabName();
        Long getCompletedCount();
        Long getAvgTimeTakenSeconds();
        Long getWithinTatCount();
        Long getDelayedCount();
    }
}
