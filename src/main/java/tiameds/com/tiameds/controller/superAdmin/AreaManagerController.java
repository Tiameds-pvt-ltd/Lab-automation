package tiameds.com.tiameds.controller.superAdmin;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.audit.AuditLogService;
import tiameds.com.tiameds.audit.helpers.FieldChangeTracker;
import tiameds.com.tiameds.dto.lab.AreaManagerDTO;
import tiameds.com.tiameds.dto.lab.AreaManagerLabsRequest;
import tiameds.com.tiameds.dto.lab.AreaManagerRequest;
import tiameds.com.tiameds.dto.lab.AreaManagerStatusRequest;
import tiameds.com.tiameds.entity.LabAuditLogs;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.services.auth.MyUserDetails;
import tiameds.com.tiameds.services.lab.AreaManagerService;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import static tiameds.com.tiameds.utils.ApiResponseHelper.errorResponseWithMessage;
import static tiameds.com.tiameds.utils.ApiResponseHelper.successResponseWithDataAndMessage;

/**
 * Super admin: create area managers and assign their labs.
 * /lab-super-admin/** is already restricted to SUPERADMIN in SpringSecurityConfig.
 */
@Slf4j
@RestController
@RequestMapping("/lab-super-admin/area-managers")
@Tag(name = "Area Managers", description = "Admins with access to several labs")
public class AreaManagerController {

    private final AreaManagerService service;
    private final AuditLogService auditLogService;
    private final FieldChangeTracker fieldChangeTracker;

    public AreaManagerController(AreaManagerService service,
                                 AuditLogService auditLogService,
                                 FieldChangeTracker fieldChangeTracker) {
        this.service = service;
        this.auditLogService = auditLogService;
        this.fieldChangeTracker = fieldChangeTracker;
    }

    @Operation(summary = "Create an area manager and assign labs")
    @PostMapping
    public ResponseEntity<?> create(@RequestBody AreaManagerRequest body, HttpServletRequest request) {
        return handle("Area manager created successfully", user -> {
            AreaManagerService.Change change = service.create(user.getId(), body);
            audit(user, "CREATE", change, request);
            return change.after();
        });
    }

    @Operation(summary = "List the area managers of your labs")
    @GetMapping
    public ResponseEntity<?> list() {
        return handle("Area managers retrieved successfully", user -> service.list(user.getId()));
    }

    @Operation(summary = "Get one area manager")
    @GetMapping("/{userId}")
    public ResponseEntity<?> get(@PathVariable Long userId) {
        return handle("Area manager retrieved successfully", user -> service.get(user.getId(), userId));
    }

    @Operation(summary = "Replace the labs assigned to an area manager")
    @PutMapping("/{userId}/labs")
    public ResponseEntity<?> replaceLabs(@PathVariable Long userId,
                                         @RequestBody AreaManagerLabsRequest body,
                                         HttpServletRequest request) {
        return handle("Labs assigned successfully", user -> {
            AreaManagerService.Change change = service.replaceLabs(user.getId(), userId, body.labIds());
            audit(user, "UPDATE", change, request);
            return change.after();
        });
    }

    @Operation(summary = "Enable or disable an area manager")
    @PutMapping("/{userId}/status")
    public ResponseEntity<?> setStatus(@PathVariable Long userId,
                                       @RequestBody AreaManagerStatusRequest body,
                                       HttpServletRequest request) {
        return handle("Area manager status updated successfully", user -> {
            AreaManagerService.Change change = service.setEnabled(user.getId(), userId, body.enabled());
            audit(user, "UPDATE", change, request);
            return change.after();
        });
    }

    private ResponseEntity<?> handle(String successMessage, Function<User, Object> work) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof MyUserDetails principal)) {
            return errorResponseWithMessage("User not found", HttpStatus.UNAUTHORIZED);
        }
        try {
            return successResponseWithDataAndMessage(successMessage, HttpStatus.OK, work.apply(principal.getUser()));
        } catch (ResponseStatusException e) {
            return errorResponseWithMessage(e.getReason(), HttpStatus.valueOf(e.getStatusCode().value()));
        } catch (Exception e) {
            log.error("Area manager operation failed: {}", e.getClass().getName(), e);
            return errorResponseWithMessage("Could not process the area manager request. Please try again",
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /** One entry per affected lab, so it shows in each lab's audit trail. Runs after the change has committed. */
    private void audit(User currentUser, String action, AreaManagerService.Change change,
                       HttpServletRequest request) {
        Map<String, Object> oldData = toAuditMap(change.before());
        Map<String, Object> newData = toAuditMap(change.after());

        Set<Long> labIds = new TreeSet<>();
        if (change.before() != null) {
            change.before().labs().forEach(lab -> labIds.add(lab.labId()));
        }
        change.after().labs().forEach(lab -> labIds.add(lab.labId()));

        for (Long labId : labIds) {
            LabAuditLogs entry = new LabAuditLogs();
            entry.setLab_id(String.valueOf(labId));
            entry.setUserId(currentUser.getId());
            entry.setUsername(currentUser.getUsername());
            entry.setRole(AreaManagerService.ROLE_SUPERADMIN);
            entry.setModule("LabAdmin");
            entry.setEntityType("User");
            entry.setEntityId(String.valueOf(change.after().id()));
            entry.setActionType(action);
            entry.setChangeReason(String.format("Area manager %s %s by %s",
                    change.after().username(), "CREATE".equals(action) ? "created" : "updated",
                    currentUser.getUsername()));
            entry.setIpAddress(Optional.ofNullable(request.getHeader("X-Forwarded-For"))
                    .orElseGet(request::getRemoteAddr));
            entry.setDeviceInfo(request.getHeader("User-Agent"));
            entry.setRequestId(request.getHeader("X-Request-ID"));
            entry.setOldValue(fieldChangeTracker.objectToJson(oldData));
            entry.setNewValue(fieldChangeTracker.objectToJson(newData));
            entry.setFieldChanged(fieldChangeTracker.fieldChangesToJson(
                    fieldChangeTracker.compareMaps(oldData, newData)));
            entry.setSeverity(LabAuditLogs.Severity.MEDIUM);
            auditLogService.persistAsync(entry);
        }
    }

    private Map<String, Object> toAuditMap(AreaManagerDTO areaManager) {
        if (areaManager == null) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", areaManager.id());
        data.put("username", areaManager.username());
        data.put("email", areaManager.email());
        data.put("enabled", areaManager.enabled());
        data.put("roles", areaManager.roles());
        data.put("labIds", areaManager.labs().stream().map(AreaManagerDTO.AssignedLab::labId).toList());
        return data;
    }
}
