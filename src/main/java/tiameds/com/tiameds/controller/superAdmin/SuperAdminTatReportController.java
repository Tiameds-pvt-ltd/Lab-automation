package tiameds.com.tiameds.controller.superAdmin;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;
import tiameds.com.tiameds.utils.ApiResponseHelper;
import tiameds.com.tiameds.utils.UserAuthService;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Super admin dashboard: test turn around time (TAT) by lab. Separate from the other dashboard controllers.
 * /lab-super-admin/** is already restricted to SUPERADMIN in SpringSecurityConfig.
 */
@RestController
@RequestMapping("/lab-super-admin/stats/tat")
@Tag(name = "Super Admin TAT Report", description = "Test TAT, time taken and average time, lab wise")
public class SuperAdminTatReportController {

    private final SuperAdminTatReportService tatReportService;
    private final UserAuthService userAuthService;

    public SuperAdminTatReportController(SuperAdminTatReportService tatReportService,
                                         UserAuthService userAuthService) {
        this.tatReportService = tatReportService;
        this.userAuthService = userAuthService;
    }

    @GetMapping("/lab-wise")
    @Operation(summary = "TAT by lab and test",
            description = "For the super admin's labs: per lab a summary, and per (lab, test) the configured TAT, "
                    + "average / min / max time taken and how many completed within or after their TAT. "
                    + "All times are in seconds. Only tests whose report was completed (and so have a recorded "
                    + "time taken) are counted. Dates default to the last 30 days; the range is at most 366 days.")
    public ResponseEntity<?> getLabWiseTat(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Long labId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + SuperAdminTatReportService.DEFAULT_PAGE_SIZE) int size) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }

        try {
            return ApiResponseHelper.successResponse("TAT by lab retrieved successfully",
                    tatReportService.getLabWiseTat(userOptional.get().getId(), startDate, endDate, labId, page, size));
        } catch (TatReportException e) {
            return ApiResponseHelper.errorResponse(e.getMessage(), e.getStatus());
        }
    }
}
