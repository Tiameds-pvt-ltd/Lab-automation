package tiameds.com.tiameds.controller.superAdmin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReport;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;
import tiameds.com.tiameds.utils.UserAuthService;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SuperAdminTatReportControllerTest {

    private SuperAdminTatReportService service;
    private UserAuthService auth;
    private SuperAdminTatReportController controller;

    @BeforeEach
    void setUp() {
        service = mock(SuperAdminTatReportService.class);
        auth = mock(UserAuthService.class);
        controller = new SuperAdminTatReportController(service, auth);
    }

    @Test
    void unauthenticatedGets401AndNothingIsQueried() {
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.getLabWiseTat("Bearer x", null, null, null, 0, 50);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        verifyNoInteractions(service);
    }

    @Test
    void passesTheCallerAndParametersToTheService() {
        User user = new User();
        user.setId(9L);
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.of(user));
        TatReport report = new TatReport("2026-12-01", "2026-12-31", List.of(), null);
        when(service.getLabWiseTat(anyLong(), any(), any(), any(), anyInt(), anyInt())).thenReturn(report);
        LocalDate start = LocalDate.of(2026, 12, 1);
        LocalDate end = LocalDate.of(2026, 12, 31);

        ResponseEntity<?> response = controller.getLabWiseTat("Bearer x", start, end, 4L, 2, 25);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(service).getLabWiseTat(eq(9L), eq(start), eq(end), eq(4L), eq(2), eq(25));
        assertSame(report, ((tiameds.com.tiameds.utils.ApiResponse<?>) response.getBody()).getData());
    }

    @Test
    void serviceProblemsKeepTheirStatus() {
        User user = new User();
        user.setId(9L);
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.of(user));
        when(service.getLabWiseTat(anyLong(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new TatReportException(HttpStatus.NOT_FOUND, "Lab not found"));

        ResponseEntity<?> response = controller.getLabWiseTat("Bearer x", null, null, 99L, 0, 50);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }
}
