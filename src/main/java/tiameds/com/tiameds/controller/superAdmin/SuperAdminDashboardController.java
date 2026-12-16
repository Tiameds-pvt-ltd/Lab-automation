package tiameds.com.tiameds.controller.superAdmin;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.*;
import tiameds.com.tiameds.utils.ApiResponseHelper;
import tiameds.com.tiameds.utils.UserAuthService;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/lab-super-admin/stats")
@Tag(name = "Super Admin Dashboard Controller", description = "Single combined stats endpoint for super admin")
public class SuperAdminDashboardController {

    // Bounded pool for fanning out the independent /all sections concurrently. Sized above
    // the number of sections (currently 10) so none of them wait on a free thread behind
    // another section's query; HikariCP's pool (40 connections, see application-dev.yml) has
    // headroom for this many concurrent DB calls from a single request.
    private static final ExecutorService DASHBOARD_EXECUTOR = Executors.newFixedThreadPool(16);

    private final LabRepository labRepository;
    private final UserRepository userRepository;
    private final VisitTestResultRepository visitTestResultRepository;
    private final BillingRepository billingRepository;
    private final VisitRepository visitRepository;
    private final DoctorRepository doctorRepository;
    private final HealthPackageRepository healthPackageRepository;
    private final UserAuthService userAuthService;
    private final DailyLabCategoryStatsRepository dailyLabCategoryStatsRepository;

    public SuperAdminDashboardController(LabRepository labRepository,
                                         UserRepository userRepository,
                                         VisitTestResultRepository visitTestResultRepository,
                                         BillingRepository billingRepository,
                                         VisitRepository visitRepository,
                                         DoctorRepository doctorRepository,
                                         HealthPackageRepository healthPackageRepository,
                                         UserAuthService userAuthService,
                                         DailyLabCategoryStatsRepository dailyLabCategoryStatsRepository) {
        this.labRepository = labRepository;
        this.userRepository = userRepository;
        this.visitTestResultRepository = visitTestResultRepository;
        this.billingRepository = billingRepository;
        this.visitRepository = visitRepository;
        this.doctorRepository = doctorRepository;
        this.healthPackageRepository = healthPackageRepository;
        this.userAuthService = userAuthService;
        this.dailyLabCategoryStatsRepository = dailyLabCategoryStatsRepository;
    }

    @GetMapping("/all")
    public ResponseEntity<?> getAllStats(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }

        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        // ── Shared data: fetched ONCE (in parallel), reused in multiple sections ──
        // Both testsByCategory and detailedBilling need testCategories.
        // Both packagesSummary and detailedBilling need packages.
        // Fetching here avoids 2 duplicate DB round-trips per request.
        CompletableFuture<List<VisitTestResultRepository.TestsByCategoryDetailedProjection>> testCategoriesFuture =
                CompletableFuture.supplyAsync(
                        () -> fetchTestCategories(userId, currentUser, startDate, endDate, hasDates, labId), DASHBOARD_EXECUTOR);
        CompletableFuture<List<HealthPackageRepository.PackageSummaryProjection>> packagesFuture =
                CompletableFuture.supplyAsync(
                        () -> fetchPackages(userId, startDate, endDate, hasDates, labId), DASHBOARD_EXECUTOR);

        // Lab-wise rollup (revenue/testCount/patientCount/pendingSamples/reportsGenerated/avgTatHours
        // per lab), sourced from daily_lab_stats instead of live joins. Only fetched for the
        // all-labs + date-range case (labId == null && hasDates), which is what buildKpis,
        // buildDashboardSummary, and buildLabPerformance previously each recomputed independently
        // via near-duplicate ~600ms live joins. Fetching once here and sharing it cuts that to a
        // single ~280ms query reused by all three sections.
        CompletableFuture<List<LabRepository.LabPerformanceSummaryProjection>> labRollupFuture;
        if (labId == null && hasDates) {
            long periodDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
            LocalDate prevEnd   = startDate.minusDays(1);
            LocalDate prevStart = prevEnd.minusDays(periodDays - 1);
            labRollupFuture = CompletableFuture.supplyAsync(() -> labRepository.getLabWiseRollupWithDateRange(
                    userId, startDate, endDate, prevStart, prevEnd,
                    toInstantStart(startDate), toInstantEnd(endDate)), DASHBOARD_EXECUTOR);
        } else {
            labRollupFuture = CompletableFuture.completedFuture(null);
        }

        List<VisitTestResultRepository.TestsByCategoryDetailedProjection> sharedTestCategories = testCategoriesFuture.join();
        List<HealthPackageRepository.PackageSummaryProjection> sharedPackages = packagesFuture.join();
        List<LabRepository.LabPerformanceSummaryProjection> sharedLabRollup = labRollupFuture.join();

        // ── Independent sections: dispatched together, run concurrently ──────────
        // None of these read each other's output (only the shared data fetched above),
        // so running them sequentially was pure wasted wall-clock: total time used to be
        // the SUM of every section's query time. Now it's roughly the MAX of the slowest one.
        CompletableFuture<Map<String, Object>> kpisFuture = CompletableFuture.supplyAsync(
                () -> buildKpis(currentUser, userId, startDate, endDate, hasDates, labId, sharedLabRollup), DASHBOARD_EXECUTOR);
        CompletableFuture<Map<String, Object>> dashboardSummaryFuture = CompletableFuture.supplyAsync(
                () -> buildDashboardSummary(userId, startDate, endDate, hasDates, labId, sharedLabRollup), DASHBOARD_EXECUTOR);
        CompletableFuture<Map<String, Object>> testsByCategoryFuture = CompletableFuture.supplyAsync(
                () -> buildTestsByCategory(currentUser, userId, startDate, endDate, hasDates, labId, sharedTestCategories), DASHBOARD_EXECUTOR);
        CompletableFuture<Map<String, Object>> revenueTrendFuture = hasDates
                ? CompletableFuture.supplyAsync(() -> buildRevenueTrend(userId, startDate, endDate, labId), DASHBOARD_EXECUTOR)
                : null;
        CompletableFuture<List<?>> revenueByLabFuture = CompletableFuture.supplyAsync(
                () -> buildRevenueByLab(userId, startDate, endDate, hasDates, labId, DASHBOARD_REVENUE_BY_LAB_LIMIT), DASHBOARD_EXECUTOR);
        CompletableFuture<List<Map<String, Object>>> labPerformanceFuture = CompletableFuture.supplyAsync(
                () -> buildLabPerformance(userId, startDate, endDate, hasDates, limit, labId, sharedLabRollup), DASHBOARD_EXECUTOR);
        CompletableFuture<List<DoctorRepository.TopReferringDoctorProjection>> topDoctorsFuture = CompletableFuture.supplyAsync(
                () -> buildTopReferringDoctors(userId, startDate, endDate, hasDates, limit, labId), DASHBOARD_EXECUTOR);
        CompletableFuture<Map<String, Object>> detailedBillingFuture = CompletableFuture.supplyAsync(
                () -> buildDetailedBilling(userId, startDate, endDate, hasDates, labId, sharedTestCategories, sharedPackages), DASHBOARD_EXECUTOR);
        CompletableFuture<Map<String, Object>> earningsByCategoryFuture = CompletableFuture.supplyAsync(
                () -> buildEarningsByCategory(currentUser, startDate, endDate, hasDates, labId), DASHBOARD_EXECUTOR);
        // packagesSummary is a pure in-memory reduction over sharedPackages (already fetched) —
        // not worth a thread hop.
        Map<String, Object> packagesSummary = buildPackagesSummary(sharedPackages);

        List<CompletableFuture<?>> allFutures = new ArrayList<>(List.of(
                kpisFuture, dashboardSummaryFuture, testsByCategoryFuture, revenueByLabFuture,
                labPerformanceFuture, topDoctorsFuture, detailedBillingFuture, earningsByCategoryFuture));
        if (revenueTrendFuture != null) {
            allFutures.add(revenueTrendFuture);
        }
        CompletableFuture.allOf(allFutures.toArray(new CompletableFuture[0])).join();

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("kpis", kpisFuture.join());
        response.put("dashboardSummary", dashboardSummaryFuture.join());
        response.put("testsByCategory", testsByCategoryFuture.join());
        if (revenueTrendFuture != null) {
            response.put("revenueTrend", revenueTrendFuture.join());
        }
        response.put("revenueByLab", revenueByLabFuture.join());
        response.put("labPerformance", labPerformanceFuture.join());
        response.put("topReferringDoctors", topDoctorsFuture.join());
        response.put("detailedBilling", detailedBillingFuture.join());
        response.put("packagesSummary", packagesSummary);
        response.put("earningsByCategory", earningsByCategoryFuture.join());

        return ApiResponseHelper.successResponse("All stats retrieved successfully", response);
    }

    @GetMapping("/grid")
    public ResponseEntity<?> getGridReport(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }

        User currentUser = userOptional.get();
        boolean hasDates = startDate != null && endDate != null;
        PageRequest pageable = PageRequest.of(page, size);

        Page<BillingRepository.GridReportRowProjection> pageResult;
        if (labId != null) {
            if (hasDates) {
                pageResult = billingRepository.getGridReportByLabIdWithDateRange(
                        labId, toInstantStart(startDate), toInstantEnd(endDate), pageable);
            } else {
                pageResult = billingRepository.getGridReportByLabId(labId, pageable);
            }
        } else if (hasDates) {
            pageResult = billingRepository.getGridReportWithDateRange(
                    currentUser.getId(), toInstantStart(startDate), toInstantEnd(endDate), pageable);
        } else {
            pageResult = billingRepository.getGridReport(currentUser.getId(), pageable);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("page",        pageResult.getNumber());
        response.put("size",        pageResult.getSize());
        response.put("totalRecords", pageResult.getTotalElements());
        response.put("totalPages",  pageResult.getTotalPages());
        response.put("rows",        pageResult.getContent());

        return ApiResponseHelper.successResponse("Grid report retrieved successfully", response);
    }

    @GetMapping("/grid/download")
    public ResponseEntity<?> downloadGridReport(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }

        User currentUser = userOptional.get();
        boolean hasDates = startDate != null && endDate != null;

        List<BillingRepository.GridReportRowProjection> rows;
        if (labId != null) {
            rows = hasDates
                ? billingRepository.getGridReportAllByLabIdWithDateRange(labId, toInstantStart(startDate), toInstantEnd(endDate))
                : billingRepository.getGridReportAllByLabId(labId);
        } else {
            rows = hasDates
                ? billingRepository.getGridReportAllWithDateRange(currentUser.getId(), toInstantStart(startDate), toInstantEnd(endDate))
                : billingRepository.getGridReportAll(currentUser.getId());
        }

        StringBuilder csv = new StringBuilder();
        csv.append("Billing ID,Billing Code,Visit ID,Visit Code,Visit Date,Visit Status,Visit Type,")
           .append("Patient ID,Patient Name,Patient Phone,Patient Code,")
           .append("Lab ID,Lab Name,Doctor Name,")
           .append("Total Amount,Discount,Net Amount,Paid Amount,Due Amount,Refund Amount,")
           .append("Payment Method,Payment Status,Billing Date,Created At,Test Names\n");

        for (BillingRepository.GridReportRowProjection r : rows) {
            csv.append(r.getBillingId()).append(",");
            csv.append(escapeCsvCell(r.getBillingCode())).append(",");
            csv.append(r.getVisitId()).append(",");
            csv.append(escapeCsvCell(r.getVisitCode())).append(",");
            csv.append(r.getVisitDate()).append(",");
            csv.append(escapeCsvCell(r.getVisitStatus())).append(",");
            csv.append(escapeCsvCell(r.getVisitType())).append(",");
            csv.append(r.getPatientId()).append(",");
            csv.append(escapeCsvCell(r.getPatientName())).append(",");
            csv.append(escapeCsvCell(r.getPatientPhone())).append(",");
            csv.append(escapeCsvCell(r.getPatientCode())).append(",");
            csv.append(r.getLabId()).append(",");
            csv.append(escapeCsvCell(r.getLabName())).append(",");
            csv.append(escapeCsvCell(r.getDoctorName())).append(",");
            csv.append(r.getTotalAmount()).append(",");
            csv.append(r.getDiscount()).append(",");
            csv.append(r.getNetAmount()).append(",");
            csv.append(r.getPaidAmount()).append(",");
            csv.append(r.getDueAmount()).append(",");
            csv.append(r.getRefundAmount()).append(",");
            csv.append(escapeCsvCell(r.getPaymentMethod())).append(",");
            csv.append(escapeCsvCell(r.getPaymentStatus())).append(",");
            csv.append(escapeCsvCell(r.getBillingDate())).append(",");
            csv.append(r.getCreatedAt()).append(",");
            csv.append(escapeCsvCell(r.getTestNames())).append("\n");
        }

        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.add(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=grid_report.csv");
        headers.add(org.springframework.http.HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8");
        return ResponseEntity.ok().headers(headers).body(csv.toString());
    }

    private String escapeCsvCell(String value) {
        if (value == null) return "";
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    // ─── split/standalone per-section endpoints (frontend fetches these independently) ──
    // Each authenticates on its own and fetches whatever shared data its builder needs,
    // since there is no cross-request sharing possible for independent HTTP calls.
    // Do NOT touch /all or /grid above — they remain for backward compatibility.

    @GetMapping("/kpis")
    public ResponseEntity<?> getKpis(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        // Standalone /kpis always uses live queries (not the daily_lab_stats rollup) so it is
        // never affected by a silent rollup failure. The rollup is still used inside /all where
        // its pre-aggregation is needed to avoid 504s under concurrent section fetches.
        Map<String, Object> result = buildKpis(currentUser, userId, startDate, endDate, hasDates, labId, null);
        return ApiResponseHelper.successResponse("KPIs retrieved successfully", result);
    }

    @GetMapping("/dashboard-summary")
    public ResponseEntity<?> getDashboardSummary(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        List<LabRepository.LabPerformanceSummaryProjection> sharedLabRollup = fetchLabRollupIfNeeded(userId, startDate, endDate, hasDates, labId);
        Map<String, Object> result = buildDashboardSummary(userId, startDate, endDate, hasDates, labId, sharedLabRollup);
        return ApiResponseHelper.successResponse("Dashboard summary retrieved successfully", result);
    }

    @GetMapping("/tests-by-category")
    public ResponseEntity<?> getTestsByCategory(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        List<VisitTestResultRepository.TestsByCategoryDetailedProjection> categories =
                fetchTestCategories(userId, currentUser, startDate, endDate, hasDates, labId);
        Map<String, Object> result = buildTestsByCategory(currentUser, userId, startDate, endDate, hasDates, labId, categories);
        return ApiResponseHelper.successResponse("Tests by category retrieved successfully", result);
    }

    @GetMapping("/revenue-trend")
    public ResponseEntity<?> getRevenueTrend(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        if (!hasDates) {
            // Mirrors getAllStats: revenueTrend is only built when a date range is supplied.
            return ApiResponseHelper.successResponse("Revenue trend retrieved successfully", Collections.emptyMap());
        }
        Map<String, Object> result = buildRevenueTrend(userId, startDate, endDate, labId);
        return ApiResponseHelper.successResponse("Revenue trend retrieved successfully", result);
    }

    @GetMapping("/revenue-by-lab")
    public ResponseEntity<?> getRevenueByLab(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId,
            @RequestParam(required = false) Integer limit) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        // No limit supplied (or <= 0) => return all labs of this super admin.
        int effectiveLimit = (limit != null && limit > 0) ? limit : Integer.MAX_VALUE;
        List<?> result = buildRevenueByLab(userId, startDate, endDate, hasDates, labId, effectiveLimit);
        return ApiResponseHelper.successResponse("Revenue by lab retrieved successfully", result);
    }

    @GetMapping("/lab-performance")
    public ResponseEntity<?> getLabPerformance(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        List<LabRepository.LabPerformanceSummaryProjection> sharedLabRollup = fetchLabRollupIfNeeded(userId, startDate, endDate, hasDates, labId);
        List<Map<String, Object>> result = buildLabPerformance(userId, startDate, endDate, hasDates, limit, labId, sharedLabRollup);
        return ApiResponseHelper.successResponse("Lab performance retrieved successfully", result);
    }

    @GetMapping("/top-referring-doctors")
    public ResponseEntity<?> getTopReferringDoctors(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        List<DoctorRepository.TopReferringDoctorProjection> result =
                buildTopReferringDoctors(userId, startDate, endDate, hasDates, limit, labId);
        return ApiResponseHelper.successResponse("Top referring doctors retrieved successfully", result);
    }

    @GetMapping("/detailed-billing")
    public ResponseEntity<?> getDetailedBilling(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        // buildDetailedBilling's "summary"/"byPaymentStatus" sections (the only parts the
        // frontend's Billing Summary card reads) come purely from summaryList/byStatus below,
        // NOT from testCategories/packages — those two params only feed the "testsSummary" and
        // "packageSummary" sections, which now have their own dedicated, cheaper endpoints
        // (/tests-by-category, /packages-summary). Refetching them here was pure wasted work:
        // the same ~150-250ms queries running twice per page load for data nobody reads from
        // this endpoint's response.
        Map<String, Object> result = buildDetailedBilling(
                userId, startDate, endDate, hasDates, labId,
                Collections.emptyList(), Collections.emptyList());
        return ApiResponseHelper.successResponse("Detailed billing retrieved successfully", result);
    }

    @GetMapping("/packages-summary")
    public ResponseEntity<?> getPackagesSummary(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        Long userId = currentUser.getId();
        boolean hasDates = startDate != null && endDate != null;

        List<HealthPackageRepository.PackageSummaryProjection> packages =
                fetchPackages(userId, startDate, endDate, hasDates, labId);
        Map<String, Object> result = buildPackagesSummary(packages);
        return ApiResponseHelper.successResponse("Packages summary retrieved successfully", result);
    }

    @GetMapping("/earnings-by-category")
    public ResponseEntity<?> getEarningsByCategory(
            @RequestHeader("Authorization") String token,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Long labId) {

        Optional<User> userOptional = userAuthService.authenticateUser(token);
        if (userOptional.isEmpty()) {
            return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
        }
        User currentUser = userOptional.get();
        boolean hasDates = startDate != null && endDate != null;

        Map<String, Object> result = buildEarningsByCategory(currentUser, startDate, endDate, hasDates, labId);
        return ApiResponseHelper.successResponse("Earnings by category retrieved successfully", result);
    }

    /**
     * Shared with getAllStats: the lab-wise rollup (from daily_lab_stats) is only fetched
     * for the all-labs + date-range case, since that's the only case buildKpis,
     * buildDashboardSummary, and buildLabPerformance actually use it for.
     */
    private List<LabRepository.LabPerformanceSummaryProjection> fetchLabRollupIfNeeded(
            Long userId, LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId) {
        if (labId != null || !hasDates) {
            return null;
        }
        long periodDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
        LocalDate prevEnd   = startDate.minusDays(1);
        LocalDate prevStart = prevEnd.minusDays(periodDays - 1);
        return labRepository.getLabWiseRollupWithDateRange(
                userId, startDate, endDate, prevStart, prevEnd,
                toInstantStart(startDate), toInstantEnd(endDate));
    }

    // ─── shared data fetchers (called once, results passed to multiple builders) ──

    private List<VisitTestResultRepository.TestsByCategoryDetailedProjection> fetchTestCategories(
            Long userId, User currentUser,
            LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId) {
        // Use the daily_lab_category_stats rollup table for all cases — pre-aggregated data
        // makes these queries milliseconds instead of the multi-join live scans that would
        // exceed the 60-second ALB timeout for large date ranges or many labs.
        if (labId != null) {
            return hasDates
                    ? dailyLabCategoryStatsRepository.rollupByCategoryForLabWithDateRange(labId, startDate, endDate)
                    : dailyLabCategoryStatsRepository.rollupByCategoryForLab(labId);
        }
        return hasDates
                ? dailyLabCategoryStatsRepository.rollupByCategoryForUserWithDateRange(userId, startDate, endDate)
                : dailyLabCategoryStatsRepository.rollupByCategoryForUser(userId);
    }

    private List<HealthPackageRepository.PackageSummaryProjection> fetchPackages(
            Long userId,
            LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId) {
        if (labId != null) {
            return hasDates
                    ? healthPackageRepository.getPackageSummaryByLabIdWithDateRange(labId, toInstantStart(startDate), toInstantEnd(endDate))
                    : healthPackageRepository.getPackageSummaryByLabId(labId);
        }
        return hasDates
                ? healthPackageRepository.getPackageSummaryBySuperAdminWithDateRange(userId, toInstantStart(startDate), toInstantEnd(endDate))
                : healthPackageRepository.getPackageSummaryBySuperAdmin(userId);
    }

    // ─── section builders ────────────────────────────────────────────────────

    private Map<String, Object> buildKpis(User currentUser, Long userId,
                                          LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId,
                                          List<LabRepository.LabPerformanceSummaryProjection> sharedLabRollup) {
        long totalLabs, totalTests, reportsGenerated, pendingSamples;
        BigDecimal totalRevenue;

        if (labId != null) {
            // Scoped to a single lab — flat counts only, no lab-wise breakdown needed
            if (hasDates) {
                LocalDateTime s = toStart(startDate);
                LocalDateTime e = toEnd(endDate);
                Instant is = toInstantStart(startDate);
                Instant ie = toInstantEnd(endDate);
                totalTests       = visitTestResultRepository.countAllTestsByLabIdAndCreatedAtBetween(labId, s, e);
                reportsGenerated = visitTestResultRepository.countCompletedReportsByLabIdAndCreatedAtBetween(labId, s, e);
                pendingSamples   = visitRepository.countPendingVisitsByLabIdAndCreatedAtBetween(labId, is, ie);
                totalRevenue     = billingRepository.sumPaidAmountByLabId(labId, is, ie);
            } else {
                totalTests       = visitTestResultRepository.countAllTestsByLabId(labId);
                reportsGenerated = visitTestResultRepository.countCompletedReportsByLabId(labId);
                pendingSamples   = visitRepository.countPendingVisitsByLabId(labId);
                totalRevenue     = billingRepository.sumPaidAmountByLabIdAllTime(labId);
            }
            totalLabs = 1;

            // These four KPIs always reflect overall static totals — never date-filtered.
            long admins      = userRepository.countByRolesNameAndLabsId("ADMIN",      labId);
            long technicians = userRepository.countByRolesNameAndLabsId("TECHNICIAN", labId);
            long deskRoles   = userRepository.countByRolesNameAndLabsId("DESKROLE",   labId);

            Map<String, Object> kpis = new LinkedHashMap<>();
            kpis.put("totalLabs",        totalLabs);
            kpis.put("totalAdmins",      admins);
            kpis.put("totalTechnicians", technicians);
            kpis.put("totalDeskRoles",   deskRoles);
            kpis.put("totalTests",       totalTests);
            kpis.put("totalRevenue",     safe(totalRevenue));
            kpis.put("reportsGenerated", reportsGenerated);
            kpis.put("pendingSamples",   pendingSamples);
            return kpis;
        }

        // All labs — include lab-wise breakdowns for role counts.
        // totalLabs and role counts are always overall static totals, never date-filtered.
        totalLabs = labRepository.countByCreatedBy(currentUser);
        if (hasDates) {
            if (sharedLabRollup != null) {
                // /all endpoint: use the daily_lab_stats rollup (pre-aggregated, avoids 504s under
                // concurrent section fetches across many labs / wide date ranges).
                totalTests       = sumLongField(sharedLabRollup, LabRepository.LabPerformanceSummaryProjection::getTestCount);
                reportsGenerated = sumLongField(sharedLabRollup, LabRepository.LabPerformanceSummaryProjection::getReportsGenerated);
                pendingSamples   = sumLongField(sharedLabRollup, LabRepository.LabPerformanceSummaryProjection::getPendingSamples);
                totalRevenue     = sumBigDecimalField(sharedLabRollup, LabRepository.LabPerformanceSummaryProjection::getRevenue);
            } else {
                // /kpis standalone endpoint: live queries — never stale, same source as the
                // individual /total-tests and /total-revenue endpoints.
                totalTests       = visitTestResultRepository.countAllTestsByLabsCreatedByAndCreatedAtBetween(currentUser, toStart(startDate), toEnd(endDate));
                reportsGenerated = visitTestResultRepository.countCompletedReportsByLabsCreatedByAndCreatedAtBetween(currentUser, toStart(startDate), toEnd(endDate));
                pendingSamples   = visitRepository.countPendingVisitsByLabsCreatedByAndCreatedAtBetween(currentUser, toInstantStart(startDate), toInstantEnd(endDate));
                totalRevenue     = billingRepository.sumPaidAmountByLabsCreatedByAndCreatedAtBetween(currentUser, toInstantStart(startDate), toInstantEnd(endDate));
            }
        } else {
            totalTests       = visitTestResultRepository.countAllTestsByLabsCreatedBy(currentUser);
            reportsGenerated = visitTestResultRepository.countCompletedReportsByLabsCreatedBy(currentUser);
            pendingSamples   = visitRepository.countPendingVisitsByLabsCreatedBy(currentUser);
            totalRevenue     = billingRepository.sumPaidAmountByLabsCreatedBy(currentUser);
        }

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalLabs",        totalLabs);
        kpis.put("totalAdmins",      buildRoleLabWise("ADMIN",      currentUser, startDate, endDate, false));
        kpis.put("totalTechnicians", buildRoleLabWise("TECHNICIAN", currentUser, startDate, endDate, false));
        kpis.put("totalDeskRoles",   buildRoleLabWise("DESKROLE",   currentUser, startDate, endDate, false));
        kpis.put("totalTests",       totalTests);
        kpis.put("totalRevenue",     safe(totalRevenue));
        kpis.put("reportsGenerated", reportsGenerated);
        kpis.put("pendingSamples",   pendingSamples);
        return kpis;
    }

    /**
     * Replaced N+1 loop (1 + N queries per role) with a single GROUP BY query.
     * Old cost: 3 × (1 + N_labs) queries. New cost: 3 queries total.
     * Labs with zero members for the given role are omitted from labWise but still
     * contribute 0 to the total — correct behaviour.
     */
    private Map<String, Object> buildRoleLabWise(String roleName, User currentUser,
                                                  LocalDate startDate, LocalDate endDate, boolean hasDates) {
        List<UserRepository.LabRoleCountProjection> counts = hasDates
                ? userRepository.countRolesByLabsCreatedByAndCreatedAtBetween(currentUser, roleName, toStart(startDate), toEnd(endDate))
                : userRepository.countRolesByLabsCreatedBy(currentUser, roleName);

        long total = 0;
        List<Map<String, Object>> labWise = new ArrayList<>(counts.size());
        for (UserRepository.LabRoleCountProjection row : counts) {
            long count = row.getCount() != null ? row.getCount() : 0L;
            total += count;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("labId",   row.getLabId());
            entry.put("labName", row.getLabName());
            entry.put("count",   count);
            labWise.add(entry);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total",   total);
        result.put("labWise", labWise);
        return result;
    }

    /**
     * Fixed: was running a full multi-lab aggregation query then Java-filtering to
     * one lab. Now routes to the single-lab SQL query when labId is specified,
     * so the DB only aggregates the relevant lab's data.
     */
    private Map<String, Object> buildDashboardSummary(Long userId,
                                                       LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId,
                                                       List<LabRepository.LabPerformanceSummaryProjection> sharedLabRollup) {
        List<LabRepository.LabPerformanceSummaryProjection> labRows;

        if (labId != null) {
            // Single-lab path: use dedicated queries that WHERE on lab_id in SQL
            if (hasDates) {
                long periodDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
                LocalDate prevEnd   = startDate.minusDays(1);
                LocalDate prevStart = prevEnd.minusDays(periodDays - 1);
                labRows = labRepository.getLabPerformanceByLabIdAndDateRange(
                        labId,
                        toInstantStart(startDate), toInstantEnd(endDate),
                        toInstantStart(prevStart), toInstantEnd(prevEnd))
                        .map(Collections::singletonList).orElse(Collections.emptyList());
            } else {
                labRows = labRepository.getLabPerformanceByLabIdAllTime(labId)
                        .map(Collections::singletonList).orElse(Collections.emptyList());
            }
        } else if (hasDates) {
            // Sourced from the shared daily_lab_stats rollup (fetched once in getAllStats)
            // instead of a second near-duplicate live join.
            labRows = sharedLabRollup;
        } else {
            labRows = labRepository.getAllLabsSummaryAllTime(userId);
        }

        BigDecimal totalRevenue    = BigDecimal.ZERO;
        long totalTests            = 0, totalPatients = 0, totalPending = 0, totalReports = 0;

        List<Map<String, Object>> labWise = new ArrayList<>();
        for (LabRepository.LabPerformanceSummaryProjection row : labRows) {
            BigDecimal rev = row.getRevenue()          != null ? row.getRevenue()          : BigDecimal.ZERO;
            long tests     = row.getTestCount()        != null ? row.getTestCount()        : 0L;
            long patients  = row.getPatientCount()     != null ? row.getPatientCount()     : 0L;
            long pending   = row.getPendingSamples()   != null ? row.getPendingSamples()   : 0L;
            long reports   = row.getReportsGenerated() != null ? row.getReportsGenerated() : 0L;

            totalRevenue  = totalRevenue.add(rev);
            totalTests   += tests;
            totalPatients+= patients;
            totalPending += pending;
            totalReports += reports;

            Map<String, Object> lab = new LinkedHashMap<>();
            lab.put("labId",            row.getLabId());
            lab.put("labName",          row.getLabName());
            lab.put("revenue",          rev.setScale(2, RoundingMode.HALF_UP));
            lab.put("tests",            tests);
            lab.put("patients",         patients);
            lab.put("pendingSamples",   pending);
            lab.put("reportsGenerated", reports);
            lab.put("avgTatHours",      row.getAvgTatHours());
            labWise.add(lab);
        }

        Map<String, Object> cumulative = new LinkedHashMap<>();
        cumulative.put("totalLabs",        labRows.size());
        cumulative.put("totalRevenue",     totalRevenue.setScale(2, RoundingMode.HALF_UP));
        cumulative.put("totalTests",       totalTests);
        cumulative.put("totalPatients",    totalPatients);
        cumulative.put("reportsGenerated", totalReports);
        cumulative.put("pendingSamples",   totalPending);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cumulative", cumulative);
        result.put("labWise",    labWise);
        return result;
    }

    /**
     * Now receives pre-fetched categories (from fetchTestCategories) to avoid the
     * duplicate DB call that buildDetailedBilling also made.
     *
     * Fixed: removed the duplicate `totalRevenue` key that was identical to `totalPaid`.
     * The billing-level paid/due totals are still fetched separately because the
     * category-projected values use proportional attribution (test_price / visit_total_price)
     * and may differ from raw billing sums when packages are mixed into visits.
     */
    private Map<String, Object> buildTestsByCategory(User currentUser, Long userId,
                                                      LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId,
                                                      List<VisitTestResultRepository.TestsByCategoryDetailedProjection> categories) {
        BigDecimal totalPaid, totalDue;

        if (labId != null) {
            if (hasDates) {
                Instant is = toInstantStart(startDate);
                Instant ie = toInstantEnd(endDate);
                totalPaid  = billingRepository.sumPaidAmountByLabId(labId, is, ie);
                totalDue   = billingRepository.sumDueAmountByLabIdAndCreatedAtBetween(labId, is, ie);
            } else {
                totalPaid  = billingRepository.sumPaidAmountByLabIdAllTime(labId);
                totalDue   = billingRepository.sumDueAmountByLabId(labId);
            }
        } else if (hasDates) {
            totalPaid  = billingRepository.sumPaidAmountByLabsCreatedByAndCreatedAtBetween(currentUser, toInstantStart(startDate), toInstantEnd(endDate));
            totalDue   = billingRepository.sumDueAmountByLabsCreatedByAndCreatedAtBetween(currentUser, toInstantStart(startDate), toInstantEnd(endDate));
        } else {
            totalPaid  = billingRepository.sumPaidAmountByLabsCreatedBy(currentUser);
            totalDue   = billingRepository.sumDueAmountByLabsCreatedBy(currentUser);
        }
        if (totalPaid == null) totalPaid = BigDecimal.ZERO;
        if (totalDue  == null) totalDue  = BigDecimal.ZERO;

        long totalTests          = categories.stream().mapToLong(VisitTestResultRepository.TestsByCategoryDetailedProjection::getTestCount).sum();
        BigDecimal totalDiscount = sumField(categories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getDiscount);
        BigDecimal totalCash     = sumField(categories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getCashRevenue);
        BigDecimal totalUpi      = sumField(categories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getUpiRevenue);
        BigDecimal totalCard     = sumField(categories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getCardRevenue);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalTests",    totalTests);
        // NOTE: totalPaid = actualReceivedAmount (cash collected); totalDue = outstanding.
        // totalGross = what was billed (before collection) across these tests' visits.
        summary.put("totalGross",    totalPaid.add(totalDue));
        summary.put("totalDiscount", totalDiscount);
        summary.put("totalPaid",     totalPaid);
        summary.put("totalDue",      totalDue);
        summary.put("totalCash",     totalCash);
        summary.put("totalUpi",      totalUpi);
        summary.put("totalCard",     totalCard);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary",    summary);
        result.put("categories", categories);
        return result;
    }

    private Map<String, Object> buildRevenueTrend(Long userId, LocalDate startDate, LocalDate endDate, Long labId) {
        Instant start = toInstantStart(startDate);
        Instant end   = toInstantEnd(endDate);
        List<BillingRepository.DailyRevenueProjection> trend;
        if (labId != null) {
            trend = billingRepository.getDailyPaidAmountTrendByLabId(labId, start, end);
        } else {
            trend = billingRepository.getDailyPaidAmountTrend(userId, start, end);
        }
        BigDecimal total = trend.stream()
                .map(BillingRepository.DailyRevenueProjection::getRevenue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalRevenue", total);
        result.put("trend",        trend);
        return result;
    }

    /** Cap used by the combined /all dashboard call (unchanged top-8 behaviour). */
    private static final int DASHBOARD_REVENUE_BY_LAB_LIMIT = 8;

    private List<?> buildRevenueByLab(Long userId,
                                      LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId, int limit) {
        if (labId != null) {
            Optional<BillingRepository.RevenueByLabProjection> opt;
            if (hasDates) {
                opt = billingRepository.getRevenueByLabIdAndDateRange(labId, toInstantStart(startDate), toInstantEnd(endDate));
            } else {
                opt = billingRepository.getRevenueByLabId(labId);
            }
            return opt.map(Collections::singletonList).orElse(Collections.emptyList());
        }
        if (hasDates) {
            return billingRepository.getRevenueByLab(userId, toInstantStart(startDate), toInstantEnd(endDate), limit);
        }
        return billingRepository.getRevenueByLabAllTime(userId, limit);
    }

    /**
     * Fixed: was applying Java-filter for labId AFTER the SQL LIMIT, meaning any lab
     * ranked below the limit (e.g. rank 11 with limit=10) would silently return empty.
     * Now routes to the single-lab SQL queries when labId is specified.
     */
    private List<Map<String, Object>> buildLabPerformance(Long userId,
                                                           LocalDate startDate, LocalDate endDate, boolean hasDates, int limit, Long labId,
                                                           List<LabRepository.LabPerformanceSummaryProjection> sharedLabRollup) {
        List<LabRepository.LabPerformanceSummaryProjection> results;

        if (labId != null) {
            // Single-lab path — no LIMIT in the SQL, correct lab in WHERE clause
            if (hasDates) {
                long periodDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
                LocalDate prevEnd   = startDate.minusDays(1);
                LocalDate prevStart = prevEnd.minusDays(periodDays - 1);
                results = labRepository.getLabPerformanceByLabIdAndDateRange(
                        labId,
                        toInstantStart(startDate), toInstantEnd(endDate),
                        toInstantStart(prevStart), toInstantEnd(prevEnd))
                        .map(Collections::singletonList).orElse(Collections.emptyList());
            } else {
                results = labRepository.getLabPerformanceByLabIdAllTime(labId)
                        .map(Collections::singletonList).orElse(Collections.emptyList());
            }
        } else if (hasDates) {
            // Sourced from the shared daily_lab_stats rollup (already ORDER BY revenue DESC in
            // SQL, fetched once in getAllStats) instead of a third near-duplicate live join.
            results = sharedLabRollup.size() > limit ? sharedLabRollup.subList(0, limit) : sharedLabRollup;
        } else {
            results = labRepository.getLabPerformanceSummaryAllTime(userId, limit);
        }

        List<Map<String, Object>> labs = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            LabRepository.LabPerformanceSummaryProjection row = results.get(i);
            BigDecimal revenue = row.getRevenue()         != null ? row.getRevenue()         : BigDecimal.ZERO;
            BigDecimal prevRev = row.getPreviousRevenue() != null ? row.getPreviousRevenue() : BigDecimal.ZERO;

            Double growthPct = null;
            if (hasDates) {
                growthPct = prevRev.compareTo(BigDecimal.ZERO) > 0
                        ? revenue.subtract(prevRev).divide(prevRev, 4, RoundingMode.HALF_UP)
                                 .multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP).doubleValue()
                        : (revenue.compareTo(BigDecimal.ZERO) > 0 ? 100.0 : 0.0);
            }

            Map<String, Object> lab = new LinkedHashMap<>();
            lab.put("rank",             i + 1);
            lab.put("labId",            row.getLabId());
            lab.put("labName",          row.getLabName());
            lab.put("revenue",          revenue);
            lab.put("tests",            row.getTestCount());
            lab.put("patients",         row.getPatientCount());
            lab.put("pendingSamples",   row.getPendingSamples());
            lab.put("avgTatHours",      row.getAvgTatHours());
            lab.put("reportsGenerated", row.getReportsGenerated());
            lab.put("growthPct",        growthPct);
            labs.add(lab);
        }
        return labs;
    }

    private List<DoctorRepository.TopReferringDoctorProjection> buildTopReferringDoctors(Long userId,
                                                                                          LocalDate startDate, LocalDate endDate, boolean hasDates, int limit, Long labId) {
        if (labId != null) {
            if (hasDates) {
                return doctorRepository.getTopReferringDoctorsByLabIdWithDateRange(labId, toInstantStart(startDate), toInstantEnd(endDate), limit);
            }
            return doctorRepository.getTopReferringDoctorsByLabId(labId, limit);
        }
        if (hasDates) {
            return doctorRepository.getTopReferringDoctorsWithDateRange(userId, toInstantStart(startDate), toInstantEnd(endDate), limit);
        }
        return doctorRepository.getTopReferringDoctors(userId, limit);
    }

    /**
     * Now receives pre-fetched testCategories and packages from the caller (getAllStats)
     * to avoid duplicate DB queries. The billing summary and byStatus projections are
     * still fetched here as they are unique to this section.
     */
    private Map<String, Object> buildDetailedBilling(Long userId,
                                                      LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId,
                                                      List<VisitTestResultRepository.TestsByCategoryDetailedProjection> testCategories,
                                                      List<HealthPackageRepository.PackageSummaryProjection> packages) {
        List<BillingRepository.DetailedBillingSummaryProjection> summaryList;
        List<BillingRepository.BillingByStatusProjection> byStatus;

        if (labId != null) {
            if (hasDates) {
                Instant iStart = toInstantStart(startDate);
                Instant iEnd   = toInstantEnd(endDate);
                summaryList = billingRepository.getDetailedBillingSummaryByLabIdWithDateRange(labId, iStart, iEnd);
                byStatus    = billingRepository.getBillingByStatusByLabIdWithDateRange(labId, iStart, iEnd);
            } else {
                summaryList = billingRepository.getDetailedBillingSummaryByLabId(labId);
                byStatus    = billingRepository.getBillingByStatusByLabId(labId);
            }
        } else if (hasDates) {
            Instant iStart = toInstantStart(startDate);
            Instant iEnd   = toInstantEnd(endDate);
            summaryList = billingRepository.getDetailedBillingSummaryWithDateRange(userId, iStart, iEnd);
            byStatus    = billingRepository.getBillingByStatusWithDateRange(userId, iStart, iEnd);
        } else {
            summaryList = billingRepository.getDetailedBillingSummary(userId);
            byStatus    = billingRepository.getBillingByStatus(userId);
        }

        BillingRepository.DetailedBillingSummaryProjection raw = summaryList.isEmpty() ? null : summaryList.get(0);

        Map<String, Object> paymentMode = new LinkedHashMap<>();
        paymentMode.put("cash", safe(raw != null ? raw.getTotalCash() : null));
        paymentMode.put("upi",  safe(raw != null ? raw.getTotalUpi()  : null));
        paymentMode.put("card", safe(raw != null ? raw.getTotalCard() : null));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalBillings", raw != null ? raw.getTotalBillings() : 0L);
        summary.put("grossBilled",   safe(raw != null ? raw.getGrossRevenue()  : null));
        summary.put("totalDiscount", safe(raw != null ? raw.getTotalDiscount() : null));
        summary.put("totalGst",      safe(raw != null ? raw.getTotalGst()      : null));
        summary.put("netBilled",     safe(raw != null ? raw.getNetRevenue()    : null));
        summary.put("totalPaid",     safe(raw != null ? raw.getTotalPaid()     : null));
        summary.put("totalDue",      safe(raw != null ? raw.getTotalDue()      : null));
        summary.put("paymentMode",   paymentMode);

        List<Map<String, Object>> statusBreakdown = new ArrayList<>();
        for (BillingRepository.BillingByStatusProjection s : byStatus) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("status",      s.getStatus());
            row.put("count",       s.getBillingCount());
            row.put("grossBilled", safe(s.getGrossRevenue()));
            row.put("discount",    safe(s.getTotalDiscount()));
            row.put("gst",         safe(s.getTotalGst()));
            row.put("netBilled",   safe(s.getNetRevenue()));
            row.put("paid",        safe(s.getTotalPaid()));
            row.put("due",         safe(s.getTotalDue()));
            statusBreakdown.add(row);
        }

        // Lab-wise breakdown (for the Billing Summary hover tooltip). Only meaningful when
        // viewing all labs; a single-lab filter already is the lab-wise view.
        List<Map<String, Object>> byLab = new ArrayList<>();
        if (labId == null) {
            List<BillingRepository.BillingByLabProjection> labRows = hasDates
                    ? billingRepository.getBillingByLabWithDateRange(userId, toInstantStart(startDate), toInstantEnd(endDate))
                    : billingRepository.getBillingByLab(userId);
            for (BillingRepository.BillingByLabProjection r : labRows) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("labId",         r.getLabId());
                row.put("labName",       r.getLabName());
                row.put("totalBillings", r.getTotalBillings());
                row.put("netBilled",     safe(r.getNetRevenue()));
                row.put("paid",          safe(r.getTotalPaid()));
                row.put("due",           safe(r.getTotalDue()));
                byLab.add(row);
            }
        }

        BigDecimal tcRevenue  = sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getRevenue);
        BigDecimal tcDiscount = sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getDiscount);
        BigDecimal tcPaid     = sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getPaidRevenue);
        BigDecimal tcDue      = sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getDueRevenue);

        Map<String, Object> testsSummary = new LinkedHashMap<>();
        testsSummary.put("totalCategories", testCategories.size());
        testsSummary.put("totalTests",  testCategories.stream().mapToLong(VisitTestResultRepository.TestsByCategoryDetailedProjection::getTestCount).sum());
        testsSummary.put("grossBilled", tcRevenue);
        testsSummary.put("discount",    tcDiscount);
        testsSummary.put("paid",        tcPaid);
        testsSummary.put("due",         tcDue);
        testsSummary.put("paymentMode", Map.of(
                "cash", sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getCashRevenue),
                "upi",  sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getUpiRevenue),
                "card", sumField(testCategories, VisitTestResultRepository.TestsByCategoryDetailedProjection::getCardRevenue)));

        BigDecimal pkgPaid = sumField(packages, HealthPackageRepository.PackageSummaryProjection::getPaidRevenue);
        BigDecimal pkgDue  = sumField(packages, HealthPackageRepository.PackageSummaryProjection::getDueRevenue);

        Map<String, Object> packageSummary = new LinkedHashMap<>();
        packageSummary.put("totalPackages", packages.size());
        packageSummary.put("totalVisits",   packages.stream().mapToLong(p -> p.getVisitCount() != null ? p.getVisitCount() : 0L).sum());
        packageSummary.put("grossBilled",   sumField(packages, HealthPackageRepository.PackageSummaryProjection::getRevenue));
        packageSummary.put("discount",      sumField(packages, HealthPackageRepository.PackageSummaryProjection::getDiscount));
        packageSummary.put("paid",          pkgPaid);
        packageSummary.put("due",           pkgDue);
        packageSummary.put("paymentMode",   Map.of(
                "cash", sumField(packages, HealthPackageRepository.PackageSummaryProjection::getCashRevenue),
                "upi",  sumField(packages, HealthPackageRepository.PackageSummaryProjection::getUpiRevenue),
                "card", sumField(packages, HealthPackageRepository.PackageSummaryProjection::getCardRevenue)));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary",         summary);
        result.put("byPaymentStatus", statusBreakdown);
        result.put("byLab",           byLab);
        result.put("testsSummary",    testsSummary);
        result.put("testCategories",  testCategories);
        result.put("packageSummary",  packageSummary);
        result.put("packages",        packages);
        return result;
    }

    /**
     * Now receives pre-fetched packages (from fetchPackages) — eliminates the
     * duplicate query that buildDetailedBilling also made.
     */
    private Map<String, Object> buildPackagesSummary(List<HealthPackageRepository.PackageSummaryProjection> packages) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalPackages",  packages.size());
        summary.put("totalVisits",    packages.stream().mapToLong(p -> p.getVisitCount() != null ? p.getVisitCount() : 0L).sum());
        summary.put("totalRevenue",   sumField(packages, HealthPackageRepository.PackageSummaryProjection::getRevenue));
        summary.put("totalDiscount",  sumField(packages, HealthPackageRepository.PackageSummaryProjection::getDiscount));
        summary.put("totalPaid",      sumField(packages, HealthPackageRepository.PackageSummaryProjection::getPaidRevenue));
        summary.put("totalDue",       sumField(packages, HealthPackageRepository.PackageSummaryProjection::getDueRevenue));
        summary.put("totalCash",      sumField(packages, HealthPackageRepository.PackageSummaryProjection::getCashRevenue));
        summary.put("totalUpi",       sumField(packages, HealthPackageRepository.PackageSummaryProjection::getUpiRevenue));
        summary.put("totalCard",      sumField(packages, HealthPackageRepository.PackageSummaryProjection::getCardRevenue));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary",  summary);
        result.put("packages", packages);
        return result;
    }

    private Map<String, Object> buildEarningsByCategory(User currentUser,
                                                         LocalDate startDate, LocalDate endDate, boolean hasDates, Long labId) {
        List<VisitTestResultRepository.TestEarningsByTestProjection> rows;

        if (labId != null) {
            if (hasDates) {
                rows = visitTestResultRepository.getEarningsByTestSnapshotByLabIdWithDateRange(labId, toStart(startDate), toEnd(endDate));
            } else {
                rows = visitTestResultRepository.getEarningsByTestSnapshotByLabId(labId);
            }
        } else {
            // Superadmin (all labs): use IN (:labIds) with idx_lab_visit_lab_id instead of
            // joining through the labs table. The single cross-all-labs query required a
            // multi-table join for tenant filtering plus an unbounded vps full-table scan,
            // both of which caused 504s on large datasets.
            List<Long> labIds = labRepository.findLabIdsByCreatedBy(currentUser.getId());
            if (labIds.isEmpty()) {
                rows = Collections.emptyList();
            } else if (hasDates) {
                rows = visitTestResultRepository.getEarningsByTestSnapshotByLabIdsWithDateRange(
                        labIds, toStart(startDate), toEnd(endDate));
            } else {
                rows = visitTestResultRepository.getEarningsByTestSnapshotByLabIds(labIds);
            }
        }

        Map<String, List<VisitTestResultRepository.TestEarningsByTestProjection>> byCategory = new LinkedHashMap<>();
        for (VisitTestResultRepository.TestEarningsByTestProjection row : rows) {
            byCategory.computeIfAbsent(row.getCategory(), k -> new ArrayList<>()).add(row);
        }

        BigDecimal grandTotalRevenue = BigDecimal.ZERO;
        BigDecimal grandTotalDue     = BigDecimal.ZERO;
        long       grandTotalTests   = 0;

        List<Map<String, Object>> categories = new ArrayList<>();
        for (Map.Entry<String, List<VisitTestResultRepository.TestEarningsByTestProjection>> entry : byCategory.entrySet()) {
            BigDecimal catRevenue = BigDecimal.ZERO;
            BigDecimal catDue     = BigDecimal.ZERO;
            long       catCount   = 0;

            List<Map<String, Object>> tests = new ArrayList<>();
            for (VisitTestResultRepository.TestEarningsByTestProjection t : entry.getValue()) {
                BigDecimal te = safe(t.getTotalEarnings());
                BigDecimal tp = safe(t.getPaidAmount());
                BigDecimal td = safe(t.getDueAmount());
                long       tc = t.getOrderedCount() != null ? t.getOrderedCount() : 0L;

                catRevenue = catRevenue.add(tp);
                catDue     = catDue.add(td);
                catCount  += tc;

                Map<String, Object> testMap = new LinkedHashMap<>();
                testMap.put("testId",        t.getTestId());
                testMap.put("testName",      t.getTestName());
                testMap.put("testCode",      t.getTestCode());
                testMap.put("price",         safe(t.getTestPrice()));
                testMap.put("orderedCount",  tc);
                testMap.put("grossEarnings", te);
                testMap.put("revenue",       tp);
                testMap.put("dueAmount",     td);
                tests.add(testMap);
            }

            grandTotalRevenue = grandTotalRevenue.add(catRevenue);
            grandTotalDue     = grandTotalDue.add(catDue);
            grandTotalTests  += catCount;

            Map<String, Object> catMap = new LinkedHashMap<>();
            catMap.put("category",   entry.getKey());
            catMap.put("testCount",  tests.size());
            catMap.put("totalTests", catCount);
            catMap.put("revenue",    catRevenue.setScale(2, RoundingMode.HALF_UP));
            catMap.put("dueAmount",  catDue.setScale(2, RoundingMode.HALF_UP));
            catMap.put("tests",      tests);
            categories.add(catMap);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalCategories", categories.size());
        summary.put("totalTests",      grandTotalTests);
        summary.put("totalRevenue",    grandTotalRevenue.setScale(2, RoundingMode.HALF_UP));
        summary.put("totalDue",        grandTotalDue.setScale(2, RoundingMode.HALF_UP));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary",    summary);
        result.put("categories", categories);
        return result;
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private BigDecimal safe(BigDecimal val) {
        return val != null ? val : BigDecimal.ZERO;
    }

    private <T> BigDecimal sumField(List<T> list, Function<T, BigDecimal> getter) {
        return list.stream()
                .map(getter)
                .filter(v -> v != null)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private <T> long sumLongField(List<T> list, Function<T, Long> getter) {
        if (list == null) return 0L;
        return list.stream().map(getter).filter(Objects::nonNull).mapToLong(Long::longValue).sum();
    }

    private <T> BigDecimal sumBigDecimalField(List<T> list, Function<T, BigDecimal> getter) {
        if (list == null) return BigDecimal.ZERO;
        return list.stream().map(getter).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private LocalDateTime toStart(LocalDate date) { return date.atStartOfDay(); }
    private LocalDateTime toEnd(LocalDate date)   { return date.atTime(LocalTime.MAX); }
    private Instant toInstantStart(LocalDate date) { return date.atStartOfDay(ZoneId.systemDefault()).toInstant(); }
    private Instant toInstantEnd(LocalDate date)   { return date.atTime(LocalTime.MAX).atZone(ZoneId.systemDefault()).toInstant(); }
}
