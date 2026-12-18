package tiameds.com.tiameds.controller.admin;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.services.lab.AdminTatReportService;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService;
import tiameds.com.tiameds.services.lab.SuperAdminTatReportService.TatReportException;
import tiameds.com.tiameds.utils.ApiResponseHelper;
import tiameds.com.tiameds.utils.UserAuthService;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Lab admin dashboard: test turn around time (TAT) for one lab. Separate from AdminStatsController.
 * /lab-admin/stats/** is already restricted to ADMIN and SUPERADMIN in SpringSecurityConfig; like the other
 * admin stats endpoints, the caller must also belong to the lab.
 */
@RestController
@RequestMapping("/lab-admin/stats")
@Tag(name = "Admin TAT Report", description = "Test TAT, time taken and average time for one lab")
public class AdminTatReportController {

    private final AdminTatReportService tatReportService;
    private final UserAuthService userAuthService;
    private final LabRepository labRepository;
    private final UserRepository userRepository;

    public AdminTatReportController(AdminTatReportService tatReportService,
                                    UserAuthService userAuthService,
                                    LabRepository labRepository,
                                    UserRepository userRepository) {
        this.tatReportService = tatReportService;
        this.userAuthService = userAuthService;
        this.labRepository = labRepository;
        this.userRepository = userRepository;
    }

    @GetMapping("/{labId}/tat")
    @Operation(summary = "TAT by test for a lab",
            description = "For the lab: a summary, and per test the configured TAT, average / min / max time taken "
                    + "and how many completed within or after their TAT. All times are in seconds. Only tests whose "
                    + "report was completed (and so have a recorded time taken) are counted. Dates default to the "
                    + "last 30 days; the range is at most 366 days.")
    public ResponseEntity<?> getTat(
            @RequestHeader("Authorization") String token,
            @PathVariable Long labId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + SuperAdminTatReportService.DEFAULT_PAGE_SIZE) int size) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        if (!labRepository.existsById(labId)) {
            return ApiResponseHelper.errorResponse("Lab not found", HttpStatus.NOT_FOUND);
        }
        if (!userRepository.existsByIdAndLabsId(userOptional.get().getId(), labId)) {
            return ApiResponseHelper.errorResponse("You are not authorized to access this lab's stats", HttpStatus.FORBIDDEN);
        }

        try {
            return ApiResponseHelper.successResponse("TAT by test retrieved successfully",
                    tatReportService.getTatForLab(labId, startDate, endDate, page, size));
        } catch (TatReportException e) {
            return ApiResponseHelper.errorResponse(e.getMessage(), e.getStatus());
        }
    }
}
