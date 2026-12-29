package tiameds.com.tiameds.controller.lab;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.audit.AuditLogService;
import tiameds.com.tiameds.dto.lab.PregnancyIdentityDTO;
import tiameds.com.tiameds.dto.lab.PregnancyIdentityRequest;
import tiameds.com.tiameds.entity.LabAuditLogs;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.services.auth.MyUserDetails;
import tiameds.com.tiameds.services.lab.PatientPregnancyIdentityService;

import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static tiameds.com.tiameds.utils.ApiResponseHelper.errorResponseWithMessage;
import static tiameds.com.tiameds.utils.ApiResponseHelper.successResponseWithDataAndMessage;

/**
 * Aadhaar details of a pregnancy patient. Allowed for the same roles as add-patient (checked here so the
 * security configuration does not need to change).
 *
 * Intentionally not {@code @Auditable}: that aspect stores request and patient data in the audit log. The
 * entries written here carry no identity data beyond the masked number.
 */
@Slf4j
@RestController
@RequestMapping("/lab/{labId}/patient/{patientId}/pregnancy-identity")
@Tag(name = "Patient Pregnancy Identity", description = "Aadhaar number and Aadhaar document of pregnancy patients")
public class PatientPregnancyIdentityController {

    private static final Set<String> ALLOWED_ROLES = Set.of("ROLE_ADMIN", "ROLE_DESKROLE", "ROLE_SUPERADMIN");

    private final PatientPregnancyIdentityService service;
    private final AuditLogService auditLogService;

    public PatientPregnancyIdentityController(PatientPregnancyIdentityService service,
                                              AuditLogService auditLogService) {
        this.service = service;
        this.auditLogService = auditLogService;
    }

    @Operation(summary = "Get the pregnancy identity details of a patient (data is null when there are none)")
    @GetMapping
    public ResponseEntity<?> get(@PathVariable Long labId, @PathVariable Long patientId,
                                 HttpServletRequest request) {
        return handle(labId, patientId, "VIEW", "Pregnancy details fetched successfully", request,
                user -> service.get(user, labId, patientId));
    }

    @Operation(summary = "Add or edit the Aadhaar number of a pregnancy patient")
    @PutMapping
    public ResponseEntity<?> save(@PathVariable Long labId, @PathVariable Long patientId,
                                  @RequestBody PregnancyIdentityRequest body,
                                  HttpServletRequest request) {
        return handle(labId, patientId, "UPDATE", "Pregnancy details saved successfully", request,
                user -> service.save(user, labId, patientId, body.aadhaarNumber()));
    }

    @Operation(summary = "Upload or replace the Aadhaar document (JPG, PNG or PDF)")
    @PutMapping(value = "/document", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> uploadDocument(@PathVariable Long labId, @PathVariable Long patientId,
                                            @RequestPart("file") MultipartFile file,
                                            HttpServletRequest request) {
        return handle(labId, patientId, "UPDATE", "Aadhaar document uploaded successfully", request,
                user -> service.uploadDocument(user, labId, patientId, file));
    }

    @Operation(summary = "Delete the Aadhaar document only")
    @DeleteMapping("/document")
    public ResponseEntity<?> deleteDocument(@PathVariable Long labId, @PathVariable Long patientId,
                                            HttpServletRequest request) {
        return handle(labId, patientId, "DELETE", "Aadhaar document deleted successfully", request,
                user -> service.deleteDocument(user, labId, patientId));
    }

    @Operation(summary = "Delete the Aadhaar number and document")
    @DeleteMapping
    public ResponseEntity<?> delete(@PathVariable Long labId, @PathVariable Long patientId,
                                    HttpServletRequest request) {
        return handle(labId, patientId, "DELETE", "Pregnancy details deleted successfully", request, user -> {
            service.delete(user, labId, patientId);
            return null;
        });
    }

    private ResponseEntity<?> handle(Long labId, Long patientId, String action, String successMessage,
                                     HttpServletRequest request, Function<User, PregnancyIdentityDTO> work) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof MyUserDetails principal)) {
            return errorResponseWithMessage("User not found", HttpStatus.UNAUTHORIZED);
        }
        Optional<String> role = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(ALLOWED_ROLES::contains)
                .findFirst();
        if (role.isEmpty()) {
            return errorResponseWithMessage("You are not allowed to manage Aadhaar details", HttpStatus.FORBIDDEN);
        }
        try {
            PregnancyIdentityDTO result = work.apply(principal.getUser());
            // A lookup that found nothing disclosed nothing, so it is not logged
            if (result != null || !"VIEW".equals(action)) {
                audit(principal.getUser(), role.get(), labId, patientId, action, result, request);
            }
            return successResponseWithDataAndMessage(successMessage, HttpStatus.OK, result);
        } catch (ResponseStatusException e) {
            return errorResponseWithMessage(e.getReason(), HttpStatus.valueOf(e.getStatusCode().value()));
        } catch (Exception e) {
            log.error("Pregnancy identity operation failed (lab {}, patient {}): {}",
                    labId, patientId, e.getClass().getName(), e);
            return errorResponseWithMessage("Could not process the Aadhaar details. Please try again",
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private void audit(User user, String role, Long labId, Long patientId, String action,
                       PregnancyIdentityDTO result, HttpServletRequest request) {
        LabAuditLogs entry = new LabAuditLogs();
        entry.setLab_id(String.valueOf(labId));
        entry.setUserId(user.getId());
        entry.setUsername(user.getUsername());
        entry.setRole(role);
        entry.setModule("Lab");
        entry.setEntityType("PatientPregnancyIdentity");
        entry.setEntityId(String.valueOf(patientId));
        entry.setActionType(action);
        entry.setIpAddress(Optional.ofNullable(request.getHeader("X-Forwarded-For")).orElseGet(request::getRemoteAddr));
        entry.setDeviceInfo(request.getHeader("User-Agent"));
        entry.setRequestId(request.getHeader("X-Request-ID"));
        if (result != null) {
            entry.setNewValue("{\"aadhaar\":\"" + result.maskedAadhaar() + "\",\"documentAttached\":"
                    + (result.documentFileName() != null) + "}");
        }
        entry.setSeverity(LabAuditLogs.Severity.MEDIUM);
        auditLogService.persistAsync(entry);
    }
}
