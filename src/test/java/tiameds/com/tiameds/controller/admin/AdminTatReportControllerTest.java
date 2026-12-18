package tiameds.com.tiameds.controller.admin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.services.lab.AdminTatReportService;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReport;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;
import tiameds.com.tiameds.utils.ApiResponse;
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

class AdminTatReportControllerTest {

    private AdminTatReportService service;
    private UserAuthService auth;
    private LabRepository labs;
    private UserRepository users;
    private AdminTatReportController controller;
    private User user;

    @BeforeEach
    void setUp() {
        service = mock(AdminTatReportService.class);
        auth = mock(UserAuthService.class);
        labs = mock(LabRepository.class);
        users = mock(UserRepository.class);
        controller = new AdminTatReportController(service, auth, labs, users);
        user = new User();
        user.setId(5L);
    }

    @Test
    void unauthenticatedGets401AndNothingElseIsChecked() {
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.getTat("Bearer x", 7L, null, null, 0, 50);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        verifyNoInteractions(labs, users, service);
    }

    @Test
    void unknownLabGets404() {
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.of(user));
        when(labs.existsById(7L)).thenReturn(false);

        ResponseEntity<?> response = controller.getTat("Bearer x", 7L, null, null, 0, 50);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        verifyNoInteractions(service);
    }

    @Test
    void aUserWhoDoesNotBelongToTheLabGets403() {
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.of(user));
        when(labs.existsById(7L)).thenReturn(true);
        when(users.existsByIdAndLabsId(5L, 7L)).thenReturn(false);

        ResponseEntity<?> response = controller.getTat("Bearer x", 7L, null, null, 0, 50);

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        verifyNoInteractions(service);
    }

    @Test
    void aMemberGetsTheReportForTheRequestedLab() {
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.of(user));
        when(labs.existsById(7L)).thenReturn(true);
        when(users.existsByIdAndLabsId(5L, 7L)).thenReturn(true);
        TatReport report = new TatReport("2026-12-01", "2026-12-31", List.of(), null);
        when(service.getTatForLab(anyLong(), any(), any(), anyInt(), anyInt())).thenReturn(report);
        LocalDate start = LocalDate.of(2026, 12, 1);
        LocalDate end = LocalDate.of(2026, 12, 31);

        ResponseEntity<?> response = controller.getTat("Bearer x", 7L, start, end, 2, 25);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(service).getTatForLab(eq(7L), eq(start), eq(end), eq(2), eq(25));
        assertSame(report, ((ApiResponse<?>) response.getBody()).getData());
    }

    @Test
    void serviceProblemsKeepTheirStatus() {
        when(auth.authenticateUser("Bearer x")).thenReturn(Optional.of(user));
        when(labs.existsById(7L)).thenReturn(true);
        when(users.existsByIdAndLabsId(5L, 7L)).thenReturn(true);
        when(service.getTatForLab(anyLong(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new TatReportException(HttpStatus.BAD_REQUEST, "size must be between 1 and 200"));

        ResponseEntity<?> response = controller.getTat("Bearer x", 7L, null, null, 0, 999);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }
}
