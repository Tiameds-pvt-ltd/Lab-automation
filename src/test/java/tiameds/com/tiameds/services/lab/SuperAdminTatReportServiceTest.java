package tiameds.com.tiameds.services.lab;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.TatReportRepository;
import tiameds.com.tiameds.repository.TatReportRepository.LabTatSummary;
import tiameds.com.tiameds.repository.TatReportRepository.TestTatRow;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReport;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SuperAdminTatReportServiceTest {

    private static final long SUPER_ADMIN = 9L;
    private static final LocalDate START = LocalDate.of(2026, 12, 1);
    private static final LocalDate END = LocalDate.of(2026, 12, 31);

    private TatReportRepository tatRepo;
    private LabRepository labRepo;
    private SuperAdminTatReportService service;

    @BeforeEach
    void setUp() {
        tatRepo = mock(TatReportRepository.class);
        labRepo = mock(LabRepository.class);
        service = new SuperAdminTatReportService(tatRepo, labRepo);
    }

    private static TestTatRow row(long labId, String lab, long testId, String test, Integer tat, long count,
                                  long avg, long min, long max, long within, long delayed) {
        TestTatRow r = mock(TestTatRow.class);
        when(r.getLabId()).thenReturn(labId);
        when(r.getLabName()).thenReturn(lab);
        when(r.getTestId()).thenReturn(testId);
        when(r.getTestName()).thenReturn(test);
        when(r.getTestCode()).thenReturn("T" + testId);
        when(r.getTurnAroundSeconds()).thenReturn(tat);
        when(r.getCompletedCount()).thenReturn(count);
        when(r.getAvgTimeTakenSeconds()).thenReturn(avg);
        when(r.getMinTimeTakenSeconds()).thenReturn(min);
        when(r.getMaxTimeTakenSeconds()).thenReturn(max);
        when(r.getWithinTatCount()).thenReturn(within);
        when(r.getDelayedCount()).thenReturn(delayed);
        return r;
    }

    private static LabTatSummary summary(long labId, String lab, Long count, Long avg, Long within, Long delayed) {
        LabTatSummary s = mock(LabTatSummary.class);
        when(s.getLabId()).thenReturn(labId);
        when(s.getLabName()).thenReturn(lab);
        when(s.getCompletedCount()).thenReturn(count);
        when(s.getAvgTimeTakenSeconds()).thenReturn(avg);
        when(s.getWithinTatCount()).thenReturn(within);
        when(s.getDelayedCount()).thenReturn(delayed);
        return s;
    }

    private void assertRejected(HttpStatus status, Runnable call) {
        TatReportException e = assertThrows(TatReportException.class, call::run);
        assertEquals(status, e.getStatus());
        verifyNoInteractions(tatRepo);
    }

    @Test
    void returnsLabSummariesAndPagedTestRows() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L, 2L, 3L));
        // build the mock rows first: creating a mock inside an unfinished when(...) breaks Mockito stubbing
        LabTatSummary alpha = summary(1, "Alpha", 4L, 2775L, 3L, 1L);
        LabTatSummary gamma = summary(3, "Gamma", 0L, null, 0L, 0L);   // no completed tests: zero counts, null average
        TestTatRow cbcRow = row(1, "Alpha", 10, "CBC", 3600, 3, 2500, 300, 5400, 2, 1);
        TestTatRow lftRow = row(1, "Alpha", 11, "LFT", null, 1, 3600, 3600, 3600, 0, 0);
        when(tatRepo.findLabTatSummaries(any(), any(), any())).thenReturn(List.of(alpha, gamma));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(3L);
        when(tatRepo.findTestTatRows(any(), any(), any(), eq(2), eq(0L))).thenReturn(List.of(cbcRow, lftRow));

        TatReport report = service.getLabWiseTat(SUPER_ADMIN, START, END, null, 0, 2);

        assertEquals("2026-12-01", report.startDate());
        assertEquals("2026-12-31", report.endDate());
        assertEquals(2, report.labs().size());
        assertEquals("Alpha", report.labs().get(0).labName());
        assertEquals(2775L, report.labs().get(0).avgTimeTakenSeconds());
        assertEquals(0L, report.labs().get(1).completedCount());
        assertNull(report.labs().get(1).avgTimeTakenSeconds());

        assertEquals(3L, report.rows().totalElements());
        assertEquals(2, report.rows().totalPages());
        assertEquals(2, report.rows().content().size());
        var cbc = report.rows().content().get(0);
        assertEquals("CBC", cbc.testName());
        assertEquals(3600, cbc.turnAroundSeconds());
        assertEquals(2500L, cbc.avgTimeTakenSeconds());
        assertEquals(300L, cbc.minTimeTakenSeconds());
        assertEquals(5400L, cbc.maxTimeTakenSeconds());
        assertEquals(2L, cbc.withinTatCount());
        assertEquals(1L, cbc.delayedCount());
        assertNull(report.rows().content().get(1).turnAroundSeconds());   // test without a TAT stays null
    }

    @Test
    void dateRangeIsWholeDaysFromStartToEndOfEndDate() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        service.getLabWiseTat(SUPER_ADMIN, START, END, null, 0, 50);

        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(tatRepo).countTestTatRows(any(), from.capture(), to.capture());
        assertEquals(START.atStartOfDay(), from.getValue());
        assertEquals(END.atTime(LocalTime.MAX), to.getValue());
    }


    @Test
    void labIdFiltersToThatLabOnly() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L, 2L));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        service.getLabWiseTat(SUPER_ADMIN, START, END, 2L, 0, 50);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(tatRepo).findLabTatSummaries(ids.capture(), any(), any());
        assertEquals(List.of(2L), List.copyOf(ids.getValue()));
    }

    @Test
    void labOfAnotherSuperAdminIsNotFound() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L, 2L));
        assertRejected(HttpStatus.NOT_FOUND, () -> service.getLabWiseTat(SUPER_ADMIN, START, END, 99L, 0, 50));
    }

    @Test
    void noLabsGivesAnEmptyReportWithoutQueries() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of());

        TatReport report = service.getLabWiseTat(SUPER_ADMIN, START, END, null, 0, 50);

        assertTrue(report.labs().isEmpty());
        assertTrue(report.rows().content().isEmpty());
        assertEquals(0L, report.rows().totalElements());
        verifyNoInteractions(tatRepo);
    }

    @Test
    void pageBeyondTheEndReturnsNoRowsAndSkipsTheRowQuery() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(3L);

        TatReport report = service.getLabWiseTat(SUPER_ADMIN, START, END, null, 5, 2);

        assertTrue(report.rows().content().isEmpty());
        assertEquals(3L, report.rows().totalElements());
        assertEquals(2, report.rows().totalPages());
        verify(tatRepo, never()).findTestTatRows(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void defaultsToTheLast30DaysEndingTodayInIst() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        TatReport report = service.getLabWiseTat(SUPER_ADMIN, null, null, null, 0, 50);

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate end = LocalDate.parse(report.endDate());
        assertTrue(!end.isBefore(today.minusDays(1)) && !end.isAfter(today));   // tolerate midnight rollover
        assertEquals(29, java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(report.startDate()), end));
    }

    @Test
    void invalidRequestsAreRejectedBeforeAnyQuery() {
        assertRejected(HttpStatus.BAD_REQUEST, () -> service.getLabWiseTat(SUPER_ADMIN, END, START, null, 0, 50));
        assertRejected(HttpStatus.BAD_REQUEST,
                () -> service.getLabWiseTat(SUPER_ADMIN, START.minusYears(2), END, null, 0, 50));
        assertRejected(HttpStatus.BAD_REQUEST, () -> service.getLabWiseTat(SUPER_ADMIN, START, END, null, -1, 50));
        assertRejected(HttpStatus.BAD_REQUEST, () -> service.getLabWiseTat(SUPER_ADMIN, START, END, null, 0, 0));
        assertRejected(HttpStatus.BAD_REQUEST, () -> service.getLabWiseTat(SUPER_ADMIN, START, END, null, 0, 201));
        verifyNoInteractions(labRepo);
    }

    @Test
    void aYearIsAllowedButMoreIsNot() {
        when(labRepo.findLabIdsByCreatedBy(SUPER_ADMIN)).thenReturn(List.of(1L));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);
        LocalDate end = LocalDate.of(2026, 12, 31);

        service.getLabWiseTat(SUPER_ADMIN, end.minusDays(365), end, null, 0, 50);                 // 366 days: ok
        assertThrows(TatReportException.class,
                () -> service.getLabWiseTat(SUPER_ADMIN, end.minusDays(366), end, null, 0, 50)); // 367 days
    }
}
