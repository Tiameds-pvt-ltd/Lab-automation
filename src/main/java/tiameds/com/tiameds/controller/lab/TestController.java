package tiameds.com.tiameds.controller.lab;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tiameds.com.tiameds.audit.AuditLogService;
import tiameds.com.tiameds.audit.helpers.FieldChangeTracker;
import tiameds.com.tiameds.dto.lab.TestDTO;
import tiameds.com.tiameds.entity.EntityType;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.LabAuditLogs;
import tiameds.com.tiameds.entity.Test;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.TestRepository;
import tiameds.com.tiameds.services.auth.MyUserDetails;
import tiameds.com.tiameds.services.auth.UserService;
import tiameds.com.tiameds.services.lab.SequenceGeneratorService;
import tiameds.com.tiameds.services.lab.TestServices;
import tiameds.com.tiameds.utils.ApiResponseHelper;
import tiameds.com.tiameds.utils.LabAccessableFilter;
import tiameds.com.tiameds.utils.TurnAroundTimeValidator;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/admin/lab")
@Tag(name = "Lab Tests", description = "Endpoints for managing lab tests")
public class TestController {

    private final LabRepository labRepository;
    private final TestRepository testRepository;
    private final LabAccessableFilter labAccessableFilter;
    private final TestServices testServices;
    private final AuditLogService auditLogService;
    private final FieldChangeTracker fieldChangeTracker;
    private final SequenceGeneratorService sequenceGeneratorService;
    private final UserService userService;

    public TestController(LabRepository labRepository,
                          TestRepository testRepository,
                          LabAccessableFilter labAccessableFilter,
                          TestServices testServices,
                          AuditLogService auditLogService,
                          FieldChangeTracker fieldChangeTracker,
                          SequenceGeneratorService sequenceGeneratorService,
                          UserService userService) {
        this.labRepository = labRepository;
        this.testRepository = testRepository;
        this.labAccessableFilter = labAccessableFilter;
        this.testServices = testServices;
        this.auditLogService = auditLogService;
        this.fieldChangeTracker = fieldChangeTracker;
        this.sequenceGeneratorService = sequenceGeneratorService;
        this.userService = userService;
    }
    // 1. Get all tests in a lab
    @Transactional
    @GetMapping("/tests")
    public ResponseEntity<?> getAllTests(
            @RequestParam Long labId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String sortOrder) {
        try {
            Optional<User> userOptional = getAuthenticatedUser();
            if (userOptional.isEmpty()) {
                return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
            }
            User currentUser = userOptional.get();
            
            if (labId == null) {
                return ApiResponseHelper.errorResponse("Lab ID is required", HttpStatus.BAD_REQUEST);
            }
            
            Optional<Lab> labOptional = labRepository.findById(labId);
            if (labOptional.isEmpty()) {
                return ApiResponseHelper.errorResponse("Lab not found", HttpStatus.NOT_FOUND);
            }
            Lab lab = labOptional.get();
            
            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.errorResponse("User is not authorized for this lab", HttpStatus.UNAUTHORIZED);
            }

            if (!labAccessableFilter.isLabAccessible(labId)) {
                return ApiResponseHelper.errorResponse("Lab is not accessible", HttpStatus.UNAUTHORIZED);
            }

            Map<String, Object> paginatedResponse = testServices.getAllTests(lab, page, size, search, category, sortOrder);
            return ApiResponseHelper.successResponseWithDataAndMessage("Tests retrieved successfully", HttpStatus.OK, paginatedResponse);

        } catch (Exception e) {
            return ApiResponseHelper.errorResponse("Error processing request: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    // /admin/lab/1/tests
    @Transactional
    @GetMapping("/{labId}/tests")
    public ResponseEntity<?> getAllTestsByLabId(
            @PathVariable Long labId) {
        try {
            Optional<User> userOptional = getAuthenticatedUser();
            if (userOptional.isEmpty()) {
                return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
            }
            User currentUser = userOptional.get();
            
            if (labId == null) {
                return ApiResponseHelper.errorResponse("Lab ID is required", HttpStatus.BAD_REQUEST);
            }
            
            Optional<Lab> labOptional = labRepository.findById(labId);
            if (labOptional.isEmpty()) {
                return ApiResponseHelper.errorResponse("Lab not found", HttpStatus.NOT_FOUND);
            }
            Lab lab = labOptional.get();
            
            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.errorResponse("User is not authorized for this lab", HttpStatus.UNAUTHORIZED);
            }

            if (!labAccessableFilter.isLabAccessible(labId)) {
                return ApiResponseHelper.errorResponse("Lab is not accessible", HttpStatus.UNAUTHORIZED);
            }

            List<TestDTO> allTests = testServices.getAllTests(lab);
            return ApiResponseHelper.successResponseWithDataAndMessage("Tests retrieved successfully", HttpStatus.OK, allTests);

        } catch (Exception e) {
            return ApiResponseHelper.errorResponse("Error processing request: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    // 2. Add a new test to a lab
    @Transactional
    @PostMapping("/{labId}/add")
    public ResponseEntity<?> addTest(
            @PathVariable Long labId,
            @RequestBody TestDTO testDTO,
            HttpServletRequest request) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Check if the lab exists in the repository
            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));

            // Check if the lab is active
            boolean isAccessible = labAccessableFilter.isLabAccessible(labId);
            if (!isAccessible) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Lab is not accessible", HttpStatus.UNAUTHORIZED, null);
            }


            // Verify if the current user is associated with the lab
            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("User is not a member of this lab", HttpStatus.UNAUTHORIZED, null);
            }


            String turnAroundError = TurnAroundTimeValidator.validate(testDTO.getTurnAroundSeconds());
            if (turnAroundError != null) {
                return ApiResponseHelper.errorResponse(turnAroundError, HttpStatus.BAD_REQUEST);
            }

            // check the test is already in the  the particular lab
            Set<Test> tests = lab.getTests();
            for (Test test : tests) {
                if (test.isActive() && test.getName().equals(testDTO.getName())) {
                    return ApiResponseHelper.successResponseWithDataAndMessage("Test already exists in the lab", HttpStatus.BAD_REQUEST, null);
                }
            }

            // Create a new Test entity from the DTO
            Test test = new Test();
            
            // Generate unique test code using sequence generator
            String testCode = sequenceGeneratorService.generateCode(labId, EntityType.TEST);
            test.setTestCode(testCode);
            
            test.setCategory(testDTO.getCategory());
            test.setName(testDTO.getName());
            test.setPrice(testDTO.getPrice());
            test.setTestNameAbbr(normalizeOptional(testDTO.getTestNameAbbr()));
            test.setTurnAroundSeconds(testDTO.getTurnAroundSeconds());

            // Add the test to the lab and maintain the bidirectional relationship
            lab.addTest(test);

            // Persist the new Test entity and update the Lab entity
            labRepository.save(lab); // This will cascade and save the Test entity if properly configured

            // Optionally, map the saved Test back to a DTO to include generated data like ID
            TestDTO savedTestDTO = toTestDTO(test);

            logTestAudit(labId,
                    "TEST_CREATE",
                    null,
                    savedTestDTO,
                    resolveChangeReason(null, savedTestDTO),
                    currentUser,
                    request);

            return ApiResponseHelper.successResponseWithDataAndMessage("Test added successfully", HttpStatus.CREATED, savedTestDTO);

        } catch (Exception e) {
            // Handle unexpected exceptions and provide meaningful error messages
            return ApiResponseHelper.successResponseWithDataAndMessage("An unexpected error occurred: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR, null);
        }
    }


    // 3. Update a test in a lab by ID only if test id and lab id are matching
    @Transactional
    @PutMapping("/{labId}/update/{testId}")
    public ResponseEntity<?> updateTest(
            @PathVariable Long labId,
            @PathVariable Long testId,
            @RequestBody TestDTO testDTO,
            HttpServletRequest request) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Check if the lab exists in the repository
            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));

            // Verify if the current user is associated with the lab
            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("User is not a member of this lab", HttpStatus.UNAUTHORIZED, null);
            }


            // Check if the lab is active
            boolean isAccessible = labAccessableFilter.isLabAccessible(labId);
            if (isAccessible == false) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Lab is not accessible", HttpStatus.UNAUTHORIZED, null);
            }

            // Check if the test exists in the repository
            Test test = testRepository.findById(testId)
                    .orElseThrow(() -> new RuntimeException("Test not found"));

            // Check if the test belongs to the lab
            if (!lab.getTests().contains(test)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Test does not belong to this lab", HttpStatus.BAD_REQUEST, null);
            }

            String turnAroundError = TurnAroundTimeValidator.validate(testDTO.getTurnAroundSeconds());
            if (turnAroundError != null) {
                return ApiResponseHelper.errorResponse(turnAroundError, HttpStatus.BAD_REQUEST);
            }

            TestDTO oldTestSnapshot = getTestSnapshot(labId, testId);

            // Update the test entity with the new data
            test.setCategory(testDTO.getCategory());
            test.setName(testDTO.getName());
            test.setPrice(testDTO.getPrice());
            test.setTestNameAbbr(normalizeOptional(testDTO.getTestNameAbbr()));
            test.setTurnAroundSeconds(testDTO.getTurnAroundSeconds());

            // Persist the updated Test entity
            testRepository.save(test);

            // Optionally, map the updated Test back to a DTO to include generated data like ID
            TestDTO updatedTestDTO = toTestDTO(test);

            logTestAudit(labId,
                    "TEST_UPDATE",
                    oldTestSnapshot,
                    updatedTestDTO,
                    resolveChangeReason(oldTestSnapshot, updatedTestDTO),
                    currentUser,
                    request);

            return ApiResponseHelper.successResponseWithDataAndMessage("Test updated successfully", HttpStatus.OK, updatedTestDTO);

        } catch (Exception e) {
            // Handle unexpected exceptions and provide meaningful error messages
            return ApiResponseHelper.successResponseWithDataAndMessage("An unexpected error occurred: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR, null);
        }
    }


    // 4 get test by id only if test id and lab id are matching
    @Transactional
    @GetMapping("/{labId}/test/{testId}")
    public ResponseEntity<?> getTest(
            @PathVariable Long labId,
            @PathVariable Long testId) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Check if the lab exists in the repository
            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));


            // Check if the lab is active
            boolean isAccessible = labAccessableFilter.isLabAccessible(labId);
            if (isAccessible == false) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Lab is not accessible", HttpStatus.UNAUTHORIZED, null);
            }

            // Verify if the current user is associated with the lab
            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("User is not a member of this lab", HttpStatus.UNAUTHORIZED, null);
            }

            // Check if the test exists in the repository
            Test test = testRepository.findById(testId)
                    .orElseThrow(() -> new RuntimeException("Test not found"));

            // Check if the test belongs to the lab
            if (!lab.getTests().contains(test)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Test does not belong to this lab", HttpStatus.BAD_REQUEST, null);
            }

            // Map the test to a DTO
            TestDTO testDTO = new TestDTO(
                    test.getId(),
                    test.getTestCode(),
                    test.getCategory(),
                    test.getName(),
                    test.getPrice(),
                    test.getCreatedAt(),
                    test.getUpdatedAt(),
                    test.getTestNameAbbr(),
                    test.getTurnAroundSeconds()
            );

            return ApiResponseHelper.successResponseWithDataAndMessage("Test retrieved successfully", HttpStatus.OK, testDTO);

        } catch (Exception e) {
            // Handle unexpected exceptions and provide meaningful error messages
            return ApiResponseHelper.successResponseWithDataAndMessage("An unexpected error occurred: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR, null);
        }

    }


    // 5. delete a test from a lab by ID only if test id and lab id are matching
    @DeleteMapping("/{labId}/remove/{testId}")
    @Transactional
    public ResponseEntity<?> removeTest(
            @PathVariable Long labId,
            @PathVariable Long testId,
            HttpServletRequest request) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Check if the lab exists in the repository
            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));

            // Verify if the current user is associated with the lab
            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.errorResponse("User is not a member of this lab", HttpStatus.UNAUTHORIZED);
            }

            // Check if the lab is active
            boolean isAccessible = labAccessableFilter.isLabAccessible(labId);
            if (isAccessible == false) {
                return ApiResponseHelper.errorResponse("Lab is not accessible", HttpStatus.UNAUTHORIZED);
            }

            // Check if the test exists in the repository
            Test test = testRepository.findById(testId)
                    .orElseThrow(() -> new RuntimeException("Test not found"));

            // Check if the test belongs to the lab
            if (!lab.getTests().contains(test)) {
                return ApiResponseHelper.errorResponse("Test does not belong to this lab", HttpStatus.BAD_REQUEST);
            }

            TestDTO oldTestSnapshot = getTestSnapshot(labId, testId);

            if (!test.isActive()) {
                return ApiResponseHelper.errorResponse("Test is already removed", HttpStatus.BAD_REQUEST);
            }

            // Soft delete: keep the row and its lab/visit/package links so history stays intact
            test.setActive(false);
            testRepository.save(test);

            logTestAudit(labId,
                    "TEST_DELETE",
                    oldTestSnapshot,
                    null,
                    resolveChangeReason(oldTestSnapshot, null),
                    currentUser,
                    request);

            return ResponseEntity.ok(ApiResponseHelper.successResponse("Test removed successfully", null).getBody());

        } catch (Exception e) {
            // Handle unexpected exceptions and provide meaningful error messages
            return ApiResponseHelper.successResponseWithDataAndMessage("An unexpected error occurred: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR, null);
        }
    }

    // 5a. activate a previously removed (inactive) test: sets isActive back to true
    @PutMapping("/{labId}/activate/{testId}")
    @Transactional
    public ResponseEntity<?> activateTest(
            @PathVariable Long labId,
            @PathVariable Long testId,
            HttpServletRequest request) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));

            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.errorResponse("User is not a member of this lab", HttpStatus.UNAUTHORIZED);
            }

            if (!labAccessableFilter.isLabAccessible(labId)) {
                return ApiResponseHelper.errorResponse("Lab is not accessible", HttpStatus.UNAUTHORIZED);
            }

            Test test = testRepository.findById(testId)
                    .orElseThrow(() -> new RuntimeException("Test not found"));

            if (!lab.getTests().contains(test)) {
                return ApiResponseHelper.errorResponse("Test does not belong to this lab", HttpStatus.BAD_REQUEST);
            }

            if (test.isActive()) {
                return ApiResponseHelper.errorResponse("Test is already active", HttpStatus.BAD_REQUEST);
            }

            // Same rule as addTest: an active test with this name must not already exist in the lab
            for (Test existing : lab.getTests()) {
                if (existing.isActive() && Objects.equals(existing.getName(), test.getName())) {
                    return ApiResponseHelper.errorResponse("An active test with the same name already exists in the lab", HttpStatus.BAD_REQUEST);
                }
            }

            TestDTO oldTestSnapshot = toTestDTO(test);

            test.setActive(true);
            testRepository.save(test);

            logTestAudit(labId,
                    "TEST_ACTIVATE",
                    oldTestSnapshot,
                    toTestDTO(test),
                    resolveChangeReason(oldTestSnapshot, toTestDTO(test)),
                    currentUser,
                    request);

            return ResponseEntity.ok(ApiResponseHelper.successResponse("Test activated successfully", null).getBody());

        } catch (Exception e) {
            return ApiResponseHelper.errorResponse("Error processing request: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    // 5b. list active tests of a lab: /admin/lab/1/tests/active
    @Transactional
    @GetMapping("/{labId}/tests/active")
    public ResponseEntity<?> getActiveTestsByLabId(
            @PathVariable Long labId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String sortOrder) {
        return listTestsByStatus(labId, true, page, size, search, category, sortOrder);
    }

    // 5c. list inactive (removed) tests of a lab: /admin/lab/1/tests/inactive
    @Transactional
    @GetMapping("/{labId}/tests/inactive")
    public ResponseEntity<?> getInactiveTestsByLabId(
            @PathVariable Long labId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String sortOrder) {
        return listTestsByStatus(labId, false, page, size, search, category, sortOrder);
    }

    private ResponseEntity<?> listTestsByStatus(Long labId, boolean active, int page, int size,
                                                String search, String category, String sortOrder) {
        try {
            Optional<User> userOptional = getAuthenticatedUser();
            if (userOptional.isEmpty()) {
                return ApiResponseHelper.errorResponse("User authentication failed", HttpStatus.UNAUTHORIZED);
            }
            User currentUser = userOptional.get();

            Optional<Lab> labOptional = labRepository.findById(labId);
            if (labOptional.isEmpty()) {
                return ApiResponseHelper.errorResponse("Lab not found", HttpStatus.NOT_FOUND);
            }
            Lab lab = labOptional.get();

            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.errorResponse("User is not authorized for this lab", HttpStatus.UNAUTHORIZED);
            }

            if (!labAccessableFilter.isLabAccessible(labId)) {
                return ApiResponseHelper.errorResponse("Lab is not accessible", HttpStatus.UNAUTHORIZED);
            }

            Map<String, Object> tests = testServices.getTestsByStatus(lab, active, page, size, search, category, sortOrder);
            return ApiResponseHelper.successResponseWithDataAndMessage(
                    (active ? "Active" : "Inactive") + " tests retrieved successfully", HttpStatus.OK, tests);

        } catch (Exception e) {
            return ApiResponseHelper.errorResponse("Error processing request: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    //6 upload csv
    @Transactional
    @PostMapping("/test/{labId}/csv/upload")
    public ResponseEntity<?> uploadCSV(
            @PathVariable Long labId,
            @RequestParam("file") MultipartFile file,
            HttpServletRequest request) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Verify lab existence and user association
            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));

            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("User is not authorized for this lab", HttpStatus.UNAUTHORIZED, null);
            }

            // Verify lab accessibility
            if (!labAccessableFilter.isLabAccessible(labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Lab is not accessible", HttpStatus.UNAUTHORIZED, null);
            }

            // Validate file type
            String contentType = file.getContentType();
            if (file.isEmpty() || contentType == null || !contentType.equals("text/csv")) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Please upload a CSV file", HttpStatus.BAD_REQUEST, null);
            }

            // Process the file and save tests
            List<Test> tests = testServices.uploadCSV(file, lab);
            // Convert saved tests to DTOs for response
            List<TestDTO> testDTOs = tests.stream()
                    .map(this::toTestDTO)
                    .collect(Collectors.toList());

            if (!testDTOs.isEmpty()) {
                String changeReason = String.format("Uploaded %d tests via CSV", testDTOs.size());
                logTestBulkUpload(labId,
                        testDTOs,
                        changeReason,
                        currentUser,
                        request);
            }
            return ApiResponseHelper.successResponseWithDataAndMessage("Tests uploaded successfully", HttpStatus.CREATED, testDTOs);
        } catch (RuntimeException e) {
            return ApiResponseHelper.errorResponse(e.getMessage(), HttpStatus.BAD_REQUEST);
        } catch (Exception e) {
            return ApiResponseHelper.errorResponse("An unexpected error occurred: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }


    // 7 download csv file of respective lab tests only
    @Transactional
    @GetMapping("/{labId}/download")
    public ResponseEntity<?> downloadCSV(
            @PathVariable Long labId) {
        try {
            User currentUser = getAuthenticatedUser()
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Verify lab existence and user association
            Lab lab = labRepository.findById(labId)
                    .orElseThrow(() -> new RuntimeException("Lab not found"));

            if (!userService.isUserMemberOfLab(currentUser.getId(), labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("User is not authorized for this lab", HttpStatus.UNAUTHORIZED, null);
            }
            // Verify lab accessibility
            if (!labAccessableFilter.isLabAccessible(labId)) {
                return ApiResponseHelper.successResponseWithDataAndMessage("Lab is not accessible", HttpStatus.UNAUTHORIZED, null);
            }
            // Generate CSV file and return as attachment
            return testServices.downloadCSV(lab);

        } catch (RuntimeException e) {
            return ApiResponseHelper.errorResponse(e.getMessage(), HttpStatus.BAD_REQUEST);
        } catch (Exception e) {
            return ApiResponseHelper.errorResponse("An unexpected error occurred: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private Optional<User> getAuthenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return Optional.empty();
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof MyUserDetails myUserDetails) {
            return Optional.of(myUserDetails.getUser());
        }
        if (principal instanceof UserDetails userDetails) {
            return userService.findByUsername(userDetails.getUsername());
        }
        if (principal instanceof String username && !"anonymousUser".equalsIgnoreCase(username)) {
            return userService.findByUsername(username);
        }
        return Optional.empty();
    }

    private void logTestAudit(Long labId,
                              String action,
                              TestDTO oldTest,
                              TestDTO newTest,
                              String changeReason,
                              User currentUser,
                              HttpServletRequest request) {
        LabAuditLogs auditLog = new LabAuditLogs();
        auditLog.setTimestamp(LocalDateTime.now());
        auditLog.setModule("Lab");
        auditLog.setEntityType("Test");
        auditLog.setLab_id(String.valueOf(labId));
        auditLog.setActionType(action);
        auditLog.setChangeReason(changeReason != null ? changeReason : "");

        if (newTest != null && newTest.getId() != 0) {
            auditLog.setEntityId(String.valueOf(newTest.getId()));
        } else if (oldTest != null && oldTest.getId() != 0) {
            auditLog.setEntityId(String.valueOf(oldTest.getId()));
        }

        if (currentUser != null) {
            auditLog.setUsername(currentUser.getUsername());
            auditLog.setUserId(currentUser.getId());
            if (currentUser.getRoles() != null && !currentUser.getRoles().isEmpty()) {
                auditLog.setRole(currentUser.getRoles().iterator().next().getName());
            }
        }

        if (request != null) {
            String ip = request.getHeader("X-Forwarded-For");
            auditLog.setIpAddress(ip != null ? ip : request.getRemoteAddr());
            auditLog.setDeviceInfo(request.getHeader("User-Agent"));
            auditLog.setRequestId(request.getHeader("X-Request-ID"));
        }

        if (oldTest != null) {
            auditLog.setOldValue(fieldChangeTracker.objectToJson(oldTest));
        }
        if (newTest != null) {
            auditLog.setNewValue(fieldChangeTracker.objectToJson(newTest));
        }

        Map<String, Object> fieldChanges = fieldChangeTracker.compareTestFields(oldTest, newTest);
        String fieldChangedJson = fieldChangeTracker.fieldChangesToJson(fieldChanges);
        if (fieldChangedJson != null) {
            auditLog.setFieldChanged(fieldChangedJson);
        }

        auditLog.setSeverity(LabAuditLogs.Severity.MEDIUM);
        auditLogService.persistAsync(auditLog);
    }

    private void logTestBulkUpload(Long labId,
                                   List<TestDTO> uploadedTests,
                                   String changeReason,
                                   User currentUser,
                                   HttpServletRequest request) {
        LabAuditLogs auditLog = new LabAuditLogs();
        auditLog.setTimestamp(LocalDateTime.now());
        auditLog.setModule("Lab");
        auditLog.setEntityType("Test");
        auditLog.setLab_id(String.valueOf(labId));
        auditLog.setActionType("TEST_UPLOAD_CSV");
        auditLog.setChangeReason(changeReason != null ? changeReason : "");

        if (currentUser != null) {
            auditLog.setUsername(currentUser.getUsername());
            auditLog.setUserId(currentUser.getId());
            if (currentUser.getRoles() != null && !currentUser.getRoles().isEmpty()) {
                auditLog.setRole(currentUser.getRoles().iterator().next().getName());
            }
        }

        if (request != null) {
            String ip = request.getHeader("X-Forwarded-For");
            auditLog.setIpAddress(ip != null ? ip : request.getRemoteAddr());
            auditLog.setDeviceInfo(request.getHeader("User-Agent"));
            auditLog.setRequestId(request.getHeader("X-Request-ID"));
        }

        auditLog.setNewValue(fieldChangeTracker.objectToJson(uploadedTests));
        auditLog.setSeverity(LabAuditLogs.Severity.MEDIUM);
        auditLogService.persistAsync(auditLog);
    }

    private TestDTO getTestSnapshot(Long labId, Long testId) {
        return testRepository.findById(testId)
                .filter(test -> test.getLabs().stream().anyMatch(l -> Objects.equals(l.getId(), labId)))
                .map(this::toTestDTO)
                .orElse(null);
    }

    private TestDTO toTestDTO(Test test) {
        return new TestDTO(
                test.getId(),
                test.getTestCode(),
                test.getCategory(),
                test.getName(),
                test.getPrice(),
                test.getCreatedAt(),
                test.getUpdatedAt(),
                test.getTestNameAbbr(),
                test.getTurnAroundSeconds()
        );
    }

    // Optional text fields: blank means "not set"
    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String resolveChangeReason(TestDTO oldTest, TestDTO newTest) {
        if (newTest != null && newTest.getName() != null) {
            return "Test " + newTest.getName();
        }
        if (oldTest != null && oldTest.getName() != null) {
            return "Test " + oldTest.getName();
        }
        return "";
    }
}
