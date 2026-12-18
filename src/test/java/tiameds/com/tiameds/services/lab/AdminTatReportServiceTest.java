package tiameds.com.tiameds.services.lab;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import tiameds.com.tiameds.repository.TatReportRepository;
import tiameds.com.tiameds.repository.TatReportRepository.LabTatSummary;
import tiameds.com.tiameds.repository.TatReportRepository.TestTatRow;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReport;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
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

class AdminTatReportServiceTest {

    private static final long LAB = 7L;
    private static final LocalDate START = LocalDate.of(2026, 12, 1);
    private static final LocalDate END = LocalDate.of(2026, 12, 31);

    private TatReportRepository tatRepo;
    private AdminTatReportService service;

    @BeforeEach
    void setUp() {
        tatRepo = mock(TatReportRepository.class);
        service = new AdminTatReportService(tatRepo);
    }

    private static TestTatRow row(String test, Integer tat, long count, long avg, long min, long max,
                                  long within, long delayed) {
        TestTatRow r = mock(TestTatRow.class);
        when(r.getLabId()).thenReturn(LAB);
        when(r.getLabName()).thenReturn("Alpha");
        when(r.getTestId()).thenReturn(10L);
        when(r.getTestName()).thenReturn(test);
        when(r.getTestCode()).thenReturn("T10");
        when(r.getTurnAroundSeconds()).thenReturn(tat);
        when(r.getCompletedCount()).thenReturn(count);
        when(r.getAvgTimeTakenSeconds()).thenReturn(avg);
        when(r.getMinTimeTakenSeconds()).thenReturn(min);
        when(r.getMaxTimeTakenSeconds()).thenReturn(max);
        when(r.getWithinTatCount()).thenReturn(within);
        when(r.getDelayedCount()).thenReturn(delayed);
        return r;
    }

    private static LabTatSummary summary(Long count, Long avg, Long within, Long delayed) {
        LabTatSummary s = mock(LabTatSummary.class);
        when(s.getLabId()).thenReturn(LAB);
        when(s.getLabName()).thenReturn("Alpha");
        when(s.getCompletedCount()).thenReturn(count);
        when(s.getAvgTimeTakenSeconds()).thenReturn(avg);
        when(s.getWithinTatCount()).thenReturn(within);
        when(s.getDelayedCount()).thenReturn(delayed);
        return s;
    }

    private void assertRejected(Runnable call) {
        TatReportException e = assertThrows(TatReportException.class, call::run);
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        verifyNoInteractions(tatRepo);
    }

    @Test
    void returnsTheLabSummaryAndPagedTestRowsForThatLabOnly() {
        // build the mock rows first: creating a mock inside an unfinished when(...) breaks Mockito stubbing
        LabTatSummary alpha = summary(4L, 2775L, 3L, 1L);
        TestTatRow cbc = row("CBC", 3600, 3, 2500, 300, 5400, 2, 1);
        TestTatRow lft = row("LFT", null, 1, 3600, 3600, 3600, 0, 0);
        when(tatRepo.findLabTatSummaries(any(), any(), any())).thenReturn(List.of(alpha));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(3L);
        when(tatRepo.findTestTatRows(any(), any(), any(), eq(2), eq(0L))).thenReturn(List.of(cbc, lft));

        TatReport report = service.getTatForLab(LAB, START, END, 0, 2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(tatRepo).findLabTatSummaries(ids.capture(), any(), any());
        assertEquals(List.of(LAB), List.copyOf(ids.getValue()));           // only the requested lab

        assertEquals(1, report.labs().size());
        assertEquals(2775L, report.labs().get(0).avgTimeTakenSeconds());
        assertEquals(3L, report.rows().totalElements());
        assertEquals(2, report.rows().totalPages());
        assertEquals("CBC", report.rows().content().get(0).testName());
        assertEquals(3600, report.rows().content().get(0).turnAroundSeconds());
        assertEquals(2500L, report.rows().content().get(0).avgTimeTakenSeconds());
        assertEquals(300L, report.rows().content().get(0).minTimeTakenSeconds());
        assertEquals(5400L, report.rows().content().get(0).maxTimeTakenSeconds());
        assertEquals(2L, report.rows().content().get(0).withinTatCount());
        assertEquals(1L, report.rows().content().get(0).delayedCount());
        assertNull(report.rows().content().get(1).turnAroundSeconds());
    }

    @Test
    void labWithNoCompletedTestsGivesZeroCountsAndAnEmptyGrid() {
        LabTatSummary empty = summary(0L, null, null, null);
        when(tatRepo.findLabTatSummaries(any(), any(), any())).thenReturn(List.of(empty));
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        TatReport report = service.getTatForLab(LAB, START, END, 0, 50);

        assertEquals(0L, report.labs().get(0).completedCount());
        assertNull(report.labs().get(0).avgTimeTakenSeconds());
        assertEquals(0L, report.labs().get(0).withinTatCount());
        assertTrue(report.rows().content().isEmpty());
        assertEquals(0, report.rows().totalPages());
        verify(tatRepo, never()).findTestTatRows(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void dateRangeIsWholeDaysFromStartToEndOfEndDate() {
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        service.getTatForLab(LAB, START, END, 0, 50);

        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(tatRepo).countTestTatRows(any(), from.capture(), to.capture());
        assertEquals(START.atStartOfDay(), from.getValue());
        assertEquals(END.atTime(LocalTime.MAX), to.getValue());
    }

    @Test
    void pageBeyondTheEndReturnsNoRowsAndSkipsTheRowQuery() {
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(3L);

        TatReport report = service.getTatForLab(LAB, START, END, 5, 2);

        assertTrue(report.rows().content().isEmpty());
        assertEquals(3L, report.rows().totalElements());
        verify(tatRepo, never()).findTestTatRows(any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    void defaultsToTheLast30Days() {
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        TatReport report = service.getTatForLab(LAB, null, null, 0, 50);

        assertEquals(29, java.time.temporal.ChronoUnit.DAYS.between(
                LocalDate.parse(report.startDate()), LocalDate.parse(report.endDate())));
    }

    @Test
    void invalidRequestsAreRejectedBeforeAnyQuery() {
        assertRejected(() -> service.getTatForLab(LAB, END, START, 0, 50));
        assertRejected(() -> service.getTatForLab(LAB, START.minusYears(2), END, 0, 50));
        assertRejected(() -> service.getTatForLab(LAB, START, END, -1, 50));
        assertRejected(() -> service.getTatForLab(LAB, START, END, 0, 0));
        assertRejected(() -> service.getTatForLab(LAB, START, END, 0, 201));
    }

    @Test
    void aYearIsAllowedButMoreIsNot() {
        when(tatRepo.countTestTatRows(any(), any(), any())).thenReturn(0L);

        service.getTatForLab(LAB, END.minusDays(365), END, 0, 50);                                 // 366 days: ok
        assertThrows(TatReportException.class, () -> service.getTatForLab(LAB, END.minusDays(366), END, 0, 50));
    }
}
