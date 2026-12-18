package tiameds.com.tiameds.services.lab;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tiameds.com.tiameds.repository.TatReportRepository;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.LabSummary;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.Rows;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReport;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TestRow;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The "TAT by test" grid for ONE lab, for the lab admin dashboard. Same data, rules and response shape as the
 * super admin grid (SuperAdminTatReportService), so the frontend can reuse the same table. The caller must already
 * have checked that the lab exists and that the user belongs to it. All times are in seconds.
 */
@Service
public class AdminTatReportService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TatReportRepository tatReportRepository;

    public AdminTatReportService(TatReportRepository tatReportRepository) {
        this.tatReportRepository = tatReportRepository;
    }

    @Transactional(readOnly = true)
    public TatReport getTatForLab(Long labId, LocalDate startDate, LocalDate endDate, int page, int size) {
        LocalDate end = endDate != null ? endDate : LocalDate.now(IST);
        LocalDate start = startDate != null ? startDate : end.minusDays(SuperAdminTatReportService.DEFAULT_RANGE_DAYS - 1L);
        if (start.isAfter(end)) {
            throw new TatReportException(HttpStatus.BAD_REQUEST, "startDate must not be after endDate");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > SuperAdminTatReportService.MAX_RANGE_DAYS) {
            throw new TatReportException(HttpStatus.BAD_REQUEST,
                    "Date range is too long; the maximum is " + SuperAdminTatReportService.MAX_RANGE_DAYS + " days");
        }
        if (page < 0) {
            throw new TatReportException(HttpStatus.BAD_REQUEST, "page must be 0 or more");
        }
        if (size < 1 || size > SuperAdminTatReportService.MAX_PAGE_SIZE) {
            throw new TatReportException(HttpStatus.BAD_REQUEST,
                    "size must be between 1 and " + SuperAdminTatReportService.MAX_PAGE_SIZE);
        }

        List<Long> labIds = List.of(labId);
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
