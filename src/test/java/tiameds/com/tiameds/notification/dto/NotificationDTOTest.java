package tiameds.com.tiameds.notification.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tiameds.com.tiameds.notification.entity.Notification;
import tiameds.com.tiameds.notification.entity.NotificationType;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class NotificationDTOTest {

    private TimeZone originalDefault;

    @BeforeEach
    void rememberDefaultZone() {
        originalDefault = TimeZone.getDefault();
    }

    @AfterEach
    void restoreDefaultZone() {
        TimeZone.setDefault(originalDefault);
    }

    private static Notification notification(LocalDateTime createdAt, LocalDateTime reviewedAt) {
        Notification n = new Notification();
        n.setId(1L);
        n.setLabId(7L);
        n.setType(NotificationType.REPORT_UPDATED);
        n.setTitle("title");
        n.setCreatedAt(createdAt);
        n.setReviewedAt(reviewedAt);
        return n;
    }

    @Test
    void storedUtcCreatedAtIsReturnedAsIstWithOffset() {
        // 10:30 UTC is 16:00 IST
        NotificationDTO dto = NotificationDTO.from(notification(LocalDateTime.of(2026, 12, 1, 10, 30, 0), null));

        OffsetDateTime createdAt = dto.getCreatedAt();
        assertEquals(ZoneOffset.ofHoursMinutes(5, 30), createdAt.getOffset());
        assertEquals(LocalDateTime.of(2026, 12, 1, 16, 0, 0), createdAt.toLocalDateTime());
        assertEquals(LocalDateTime.of(2026, 12, 1, 10, 30, 0).toInstant(ZoneOffset.UTC), createdAt.toInstant());
        assertNull(dto.getReviewedAt());
    }

    @Test
    void reviewedAtIsConvertedTheSameWay() {
        NotificationDTO dto = NotificationDTO.from(
                notification(LocalDateTime.of(2026, 12, 1, 10, 30), LocalDateTime.of(2026, 12, 1, 20, 45, 10)));

        // 20:45:10 UTC rolls over to 02:15:10 IST the next day
        assertEquals(LocalDateTime.of(2026, 12, 2, 2, 15, 10), dto.getReviewedAt().toLocalDateTime());
        assertEquals(ZoneOffset.ofHoursMinutes(5, 30), dto.getReviewedAt().getOffset());
    }

    @Test
    void resultDoesNotDependOnTheJvmDefaultZone() {
        LocalDateTime stored = LocalDateTime.of(2026, 12, 1, 10, 30);
        for (String zone : new String[]{"UTC", "Asia/Kolkata", "America/New_York"}) {
            TimeZone.setDefault(TimeZone.getTimeZone(zone));
            OffsetDateTime createdAt = NotificationDTO.from(notification(stored, null)).getCreatedAt();
            assertEquals(LocalDateTime.of(2026, 12, 1, 16, 0), createdAt.toLocalDateTime(), "JVM zone " + zone);
            assertEquals(ZoneOffset.ofHoursMinutes(5, 30), createdAt.getOffset(), "JVM zone " + zone);
        }
    }

    @Test
    void jsonCarriesAnExplicitOffsetNotAZonelessString() throws Exception {
        // Same settings Spring Boot applies by default: JavaTimeModule, ISO strings instead of numeric timestamps
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        NotificationDTO dto = NotificationDTO.from(
                notification(LocalDateTime.of(2026, 12, 1, 10, 30), LocalDateTime.of(2026, 12, 1, 11, 0)));
        JsonNode json = mapper.readTree(mapper.writeValueAsString(dto));

        assertEquals("2026-12-01T16:00:00+05:30", json.get("createdAt").asText());
        assertEquals("2026-12-01T16:30:00+05:30", json.get("reviewedAt").asText());
    }

    @Test
    void toIstKeepsNullAsNull() {
        assertNull(NotificationDTO.toIst(null));
    }
}
