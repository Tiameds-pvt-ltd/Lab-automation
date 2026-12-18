package tiameds.com.tiameds.services.lab;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import tiameds.com.tiameds.entity.VisitEntity;
import tiameds.com.tiameds.entity.VisitSample;
import tiameds.com.tiameds.entity.VisitTestResult;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.ReportRepository;
import tiameds.com.tiameds.repository.TestRepository;
import tiameds.com.tiameds.repository.VisitRepository;
import tiameds.com.tiameds.repository.VisitSampleRepository;
import tiameds.com.tiameds.repository.VisitTestResultRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * VisitSample.createdAt is a zoneless LocalDateTime held as UTC. The visit-list endpoint (sampleCollectedAt) and the
 * TAT calculation (actualTatSeconds) must read it the same way whatever the JVM default zone is.
 */
class ReportServiceSampleTimeTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    // collected at 10:00 UTC = 15:30 IST
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 1, 1, 10, 0, 0);
    private static final Instant COLLECTED_INSTANT = Instant.parse("2026-01-01T10:00:00Z");
    // completed 2h 5m 30s later
    private static final Instant COMPLETED_AT = Instant.parse("2026-01-01T12:05:30Z");

    private TimeZone originalDefault;

    @BeforeEach
    void rememberDefaultZone() {
        originalDefault = TimeZone.getDefault();
    }

    @AfterEach
    void restoreDefaultZone() {
        TimeZone.setDefault(originalDefault);
    }

    private static VisitSample sampleCreatedAt(LocalDateTime createdAt) {
        VisitSample sample = new VisitSample();
        sample.setCreatedAt(createdAt);
        return sample;
    }

    private static VisitEntity visitWithSamples(LocalDateTime... createdAts) {
        VisitEntity visit = new VisitEntity();
        for (LocalDateTime createdAt : createdAts) {
            visit.getVisitSamples().add(sampleCreatedAt(createdAt));
        }
        return visit;
    }

    private static ReportService reportService(VisitSampleRepository visitSampleRepository, TestRepository testRepository) {
        ReportService service = new ReportService(
                mock(ReportRepository.class), mock(VisitRepository.class), testRepository, mock(LabRepository.class),
                mock(VisitTestResultRepository.class), mock(SequenceGeneratorService.class),
                mock(ApplicationEventPublisher.class), visitSampleRepository);
        service.clock = Clock.fixed(COMPLETED_AT, ZoneOffset.UTC);
        return service;
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Asia/Kolkata"})
    void sampleCollectedAtIsTheSameInEveryJvmZone(String jvmZone) {
        TimeZone.setDefault(TimeZone.getTimeZone(jvmZone));

        String sampleCollectedAt = ReportService.resolveSampleCollectedDateTime(visitWithSamples(CREATED_AT));

        assertEquals("2026-01-01T15:30:00+05:30", sampleCollectedAt);
        // and it is the IST rendering of that same instant
        assertEquals(COLLECTED_INSTANT.atZone(IST).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), sampleCollectedAt);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Asia/Kolkata"})
    void actualTatIsTheSameInEveryJvmZone(String jvmZone) {
        TimeZone.setDefault(TimeZone.getTimeZone(jvmZone));
        VisitSampleRepository visitSamples = mock(VisitSampleRepository.class);
        TestRepository tests = mock(TestRepository.class);
        when(visitSamples.findLatestCollectedAtByVisitId(1L)).thenReturn(CREATED_AT);
        tiameds.com.tiameds.entity.Test test = new tiameds.com.tiameds.entity.Test();
        test.setTurnAroundSeconds(3600);
        when(tests.findById(5L)).thenReturn(Optional.of(test));

        VisitTestResult result = new VisitTestResult();
        reportService(visitSamples, tests).recordTatOnFirstCompletion(result, 1L, 5L);

        assertEquals(2 * 3600 + 5 * 60 + 30, result.getActualTatSeconds());   // 7530
        assertEquals(3600, result.getTargetTatSeconds());
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Asia/Kolkata"})
    void visitListAndTatAgreeForTheSameSample(String jvmZone) {
        TimeZone.setDefault(TimeZone.getTimeZone(jvmZone));
        VisitSampleRepository visitSamples = mock(VisitSampleRepository.class);
        when(visitSamples.findLatestCollectedAtByVisitId(1L)).thenReturn(CREATED_AT);

        String sampleCollectedAt = ReportService.resolveSampleCollectedDateTime(visitWithSamples(CREATED_AT));
        VisitTestResult result = new VisitTestResult();
        reportService(visitSamples, mock(TestRepository.class)).recordTatOnFirstCompletion(result, 1L, null);

        // completed - sampleCollectedAt (as the frontend would read it) == the stored actual TAT
        long fromSampleCollectedAt = Duration.between(OffsetDateTime.parse(sampleCollectedAt).toInstant(), COMPLETED_AT).getSeconds();
        assertEquals((int) fromSampleCollectedAt, result.getActualTatSeconds());
        assertNull(result.getTargetTatSeconds());
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Asia/Kolkata"})
    void latestSampleIsUsedAndNoSampleGivesNull(String jvmZone) {
        TimeZone.setDefault(TimeZone.getTimeZone(jvmZone));

        assertEquals("2026-01-01T16:30:00+05:30", ReportService.resolveSampleCollectedDateTime(
                visitWithSamples(CREATED_AT, CREATED_AT.plusHours(1), CREATED_AT.minusHours(3))));
        assertNull(ReportService.resolveSampleCollectedDateTime(visitWithSamples()));
    }
}
