package tiameds.com.tiameds.services.lab;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.TatReportRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Builds the super admin "TAT by lab" grid: for each lab the tests whose report was completed in the date range,
 * with the test's TAT, the average / min / max time taken, and how many finished within / after their TAT.
 * Scoped to the labs the super admin created. All times are in seconds.
 */
@Service
public class SuperAdminTatReportService {

    public static final int DEFAULT_RANGE_DAYS = 30;
    public static final int MAX_RANGE_DAYS = 366;
    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 200;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** A request problem the controller turns into an error response. */
    public static class TatReportException extends RuntimeException {
        private final HttpStatus status;

        public TatReportException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus getStatus() {
            return status;
        }
    }

    public record LabSummary(Long labId, String labName, long completedCount, Long avgTimeTakenSeconds,
                             long withinTatCount, long delayedCount) {
    }

    public record TestRow(Long labId, String labName, Long testId, String testName, String testCode,
                          Integer turnAroundSeconds, long completedCount, Long avgTimeTakenSeconds,
                          Long minTimeTakenSeconds, Long maxTimeTakenSeconds, long withinTatCount,
                          long delayedCount) {
    }

    public record Rows(List<TestRow> content, int page, int size, long totalElements, int totalPages) {
    }

    public record TatReport(String startDate, String endDate, List<LabSummary> labs, Rows rows) {
    }

    private final TatReportRepository tatReportRepository;
    private final LabRepository labRepository;

    public SuperAdminTatReportService(TatReportRepository tatReportRepository, LabRepository labRepository) {
        this.tatReportRepository = tatReportRepository;
        this.labRepository = labRepository;
    }

    @Transactional(readOnly = true)
    public TatReport getLabWiseTat(Long superAdminId, LocalDate startDate, LocalDate endDate, Long labId,
                                   int page, int size) {
        LocalDate end = endDate != null ? endDate : LocalDate.now(IST);
        LocalDate start = startDate != null ? startDate : end.minusDays(DEFAULT_RANGE_DAYS - 1L);
        if (start.isAfter(end)) {
            throw new TatReportException(HttpStatus.BAD_REQUEST, "startDate must not be after endDate");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_RANGE_DAYS) {
            throw new TatReportException(HttpStatus.BAD_REQUEST,
                    "Date range is too long; the maximum is " + MAX_RANGE_DAYS + " days");
        }
        if (page < 0) {
            throw new TatReportException(HttpStatus.BAD_REQUEST, "page must be 0 or more");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new TatReportException(HttpStatus.BAD_REQUEST, "size must be between 1 and " + MAX_PAGE_SIZE);
        }

        // Only the super admin's own labs; a lab id that is not theirs is reported as not found.
        List<Long> labIds = labRepository.findLabIdsByCreatedBy(superAdminId);
        if (labId != null) {
            if (!labIds.contains(labId)) {
                throw new TatReportException(HttpStatus.NOT_FOUND, "Lab not found");
            }
            labIds = List.of(labId);
        }
        if (labIds.isEmpty()) {
            return new TatReport(start.toString(), end.toString(), List.of(), new Rows(List.of(), page, size, 0, 0));
        }

        // same day bucketing as the other dashboard queries on visit_test_result.created_at
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = end.atTime(LocalTime.MAX);

        List<LabSummary> labs = tatReportRepository.findLabTatSummaries(labIds, from, to).stream()
                .map(s -> new LabSummary(s.getLabId(), s.getLabName(), orZero(s.getCompletedCount()),
                        s.getAvgTimeTakenSeconds(), orZero(s.getWithinTatCount()), orZero(s.getDelayedCount())))
                .toList();

        long total = tatReportRepository.countTestTatRows(labIds, from, to);
        List<TestRow> content = total == 0 || (long) page * size >= total
                ? List.of()
                : tatReportRepository.findTestTatRows(labIds, from, to, size, (long) page * size).stream()
                .map(r -> new TestRow(r.getLabId(), r.getLabName(), r.getTestId(), r.getTestName(), r.getTestCode(),
                        r.getTurnAroundSeconds(), orZero(r.getCompletedCount()), r.getAvgTimeTakenSeconds(),
                        r.getMinTimeTakenSeconds(), r.getMaxTimeTakenSeconds(), orZero(r.getWithinTatCount()),
                        orZero(r.getDelayedCount())))
                .toList();
        int totalPages = (int) ((total + size - 1) / size);

        return new TatReport(start.toString(), end.toString(), labs, new Rows(content, page, size, total, totalPages));
    }

    private static long orZero(Long value) {
        return value == null ? 0L : value;
    }
}
