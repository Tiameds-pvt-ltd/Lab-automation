package tiameds.com.tiameds.controller.lab;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import tiameds.com.tiameds.audit.Auditable;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.services.auth.MyUserDetails;
import tiameds.com.tiameds.services.lab.BillingPaymentDocumentService;

import java.util.Set;
import java.util.function.Function;

import static tiameds.com.tiameds.utils.ApiResponseHelper.errorResponseWithMessage;
import static tiameds.com.tiameds.utils.ApiResponseHelper.successResponseWithDataAndMessage;

/**
 * Payment proof files of a bill. Allowed for the same roles as add-patient (checked here so the security
 * configuration does not need to change).
 */
@Slf4j
@RestController
@RequestMapping("/lab/{labId}/billing/{billingId}/payment-documents")
@Tag(name = "Billing Payment Documents", description = "Upload, view, replace and delete payment proofs of a bill")
public class BillingPaymentDocumentController {

    private static final Set<String> ALLOWED_ROLES = Set.of("ROLE_ADMIN", "ROLE_DESKROLE", "ROLE_SUPERADMIN");

    private final BillingPaymentDocumentService service;

    public BillingPaymentDocumentController(BillingPaymentDocumentService service) {
        this.service = service;
    }

    @Operation(summary = "List payment documents of a bill")
    @GetMapping
    public ResponseEntity<?> list(@PathVariable Long labId, @PathVariable Long billingId) {
        return handle(HttpStatus.OK, "Payment documents fetched successfully",
                user -> service.list(user, labId, billingId));
    }

    @Operation(summary = "Get one payment document")
    @GetMapping("/{documentId}")
    public ResponseEntity<?> get(@PathVariable Long labId, @PathVariable Long billingId,
                                 @PathVariable Long documentId) {
        return handle(HttpStatus.OK, "Payment document fetched successfully",
                user -> service.get(user, labId, billingId, documentId));
    }

    @Operation(summary = "Upload a payment document (JPG, PNG or PDF)")
    @Auditable(module = "Lab")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> upload(@PathVariable Long labId, @PathVariable Long billingId,
                                    @RequestParam(required = false) Long transactionId,
                                    @RequestPart("file") MultipartFile file) {
        return handle(HttpStatus.CREATED, "Payment document uploaded successfully",
                user -> service.upload(user, labId, billingId, transactionId, file));
    }

    @Operation(summary = "Replace the file of a payment document")
    @Auditable(module = "Lab")
    @PutMapping(value = "/{documentId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> replace(@PathVariable Long labId, @PathVariable Long billingId,
                                     @PathVariable Long documentId,
                                     @RequestPart("file") MultipartFile file) {
        return handle(HttpStatus.OK, "Payment document replaced successfully",
                user -> service.replace(user, labId, billingId, documentId, file));
    }

    @Operation(summary = "Delete a payment document")
    @Auditable(module = "Lab")
    @DeleteMapping("/{documentId}")
    public ResponseEntity<?> delete(@PathVariable Long labId, @PathVariable Long billingId,
                                    @PathVariable Long documentId) {
        return handle(HttpStatus.OK, "Payment document deleted successfully", user -> {
            service.delete(user, labId, billingId, documentId);
            return null;
        });
    }

    private ResponseEntity<?> handle(HttpStatus successStatus, String successMessage, Function<User, Object> action) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof MyUserDetails principal)) {
            return errorResponseWithMessage("User not found", HttpStatus.UNAUTHORIZED);
        }
        boolean allowed = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(ALLOWED_ROLES::contains);
        if (!allowed) {
            return errorResponseWithMessage("You are not allowed to manage payment documents", HttpStatus.FORBIDDEN);
        }
        try {
            return successResponseWithDataAndMessage(successMessage, successStatus, action.apply(principal.getUser()));
        } catch (ResponseStatusException e) {
            return errorResponseWithMessage(e.getReason(), HttpStatus.valueOf(e.getStatusCode().value()));
        } catch (Exception e) {
            log.error("Payment document operation failed: {}", e.getMessage(), e);
            return errorResponseWithMessage("Payment document operation failed. Please try again",
                    HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
