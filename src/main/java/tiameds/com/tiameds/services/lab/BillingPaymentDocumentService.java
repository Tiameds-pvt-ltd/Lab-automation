package tiameds.com.tiameds.services.lab;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.dto.lab.BillingPaymentDocumentDTO;
import tiameds.com.tiameds.entity.BillingPaymentDocumentEntity;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.BillingPaymentDocumentRepository;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.utils.LabAccessableFilter;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Create / read / replace / delete of payment proofs attached to a bill.
 *
 * The S3 upload happens outside any database transaction so a slow upload never holds a pooled connection.
 * If the database write then fails, the uploaded object is removed.
 */
@Slf4j
@Service
public class BillingPaymentDocumentService {

    private static final int MAX_DOCUMENTS_PER_BILLING = 10;
    private static final int MAX_FILE_NAME_LENGTH = 200;
    private static final String DUPLICATE_INDEX = "uq_billing_payment_document_content";

    private final BillingPaymentDocumentRepository repository;
    private final LabRepository labRepository;
    private final UserRepository userRepository;
    private final LabAccessableFilter labAccessableFilter;
    private final PaymentDocumentStorage storage;
    private final TransactionTemplate transaction;
    private final long maxFileSizeBytes;

    public BillingPaymentDocumentService(BillingPaymentDocumentRepository repository,
                                         LabRepository labRepository,
                                         UserRepository userRepository,
                                         LabAccessableFilter labAccessableFilter,
                                         PaymentDocumentStorage storage,
                                         PlatformTransactionManager transactionManager,
                                         @Value("${billing.payment-document.max-size-bytes:5242880}") long maxFileSizeBytes) {
        this.repository = repository;
        this.labRepository = labRepository;
        this.userRepository = userRepository;
        this.labAccessableFilter = labAccessableFilter;
        this.storage = storage;
        this.transaction = new TransactionTemplate(transactionManager);
        this.maxFileSizeBytes = maxFileSizeBytes;
    }

    public List<BillingPaymentDocumentDTO> list(User user, Long labId, Long billingId) {
        requireAccess(user, labId, billingId);
        return repository.findByLabIdAndBillingIdAndDeletedAtIsNullOrderByIdAsc(labId, billingId)
                .stream()
                .map(this::toDto)
                .toList();
    }

    public BillingPaymentDocumentDTO get(User user, Long labId, Long billingId, Long documentId) {
        requireAccess(user, labId, billingId);
        return toDto(findActive(labId, billingId, documentId));
    }

    public BillingPaymentDocumentDTO upload(User user, Long labId, Long billingId, Long transactionId,
                                            MultipartFile file) {
        requireAccess(user, labId, billingId);
        if (transactionId != null && !repository.transactionBelongsToBilling(transactionId, billingId)) {
            throw error(HttpStatus.BAD_REQUEST, "Transaction does not belong to this bill");
        }
        ValidatedFile validated = validate(file);
        // Checked before uploading (to avoid pointless S3 writes) and again inside the transaction
        requireRoomFor(billingId, validated.sha256());

        BillingPaymentDocumentEntity document = newDocument(user, labId, billingId, validated);
        document.setTransactionId(transactionId);

        return toDto(store(document, validated, () -> {
            requireRoomFor(billingId, validated.sha256());
            return repository.saveAndFlush(document);
        }));
    }

    /**
     * Stores the new file as a new document and marks the old one deleted, keeping the history.
     */
    public BillingPaymentDocumentDTO replace(User user, Long labId, Long billingId, Long documentId,
                                             MultipartFile file) {
        requireAccess(user, labId, billingId);
        BillingPaymentDocumentEntity existing = findActive(labId, billingId, documentId);
        ValidatedFile validated = validate(file);

        BillingPaymentDocumentEntity document = newDocument(user, labId, billingId, validated);
        document.setTransactionId(existing.getTransactionId());
        document.setReplacesDocumentId(existing.getId());

        return toDto(store(document, validated, () -> {
            if (repository.softDelete(documentId, labId, billingId, Instant.now(), user.getUsername()) == 0) {
                throw error(HttpStatus.CONFLICT, "This document was changed by someone else. Refresh and try again");
            }
            if (repository.existsByBillingIdAndSha256AndDeletedAtIsNull(billingId, validated.sha256())) {
                throw error(HttpStatus.CONFLICT, "This file is already attached to the bill");
            }
            return repository.saveAndFlush(document);
        }));
    }

    public void delete(User user, Long labId, Long billingId, Long documentId) {
        requireAccess(user, labId, billingId);
        transaction.executeWithoutResult(status -> {
            if (repository.softDelete(documentId, labId, billingId, Instant.now(), user.getUsername()) == 0) {
                throw error(HttpStatus.NOT_FOUND, "Document not found");
            }
        });
        log.info("Payment document {} of bill {} (lab {}) deleted by {}", documentId, billingId, labId, user.getUsername());
    }

    private BillingPaymentDocumentEntity store(BillingPaymentDocumentEntity document,
                                               ValidatedFile file,
                                               java.util.function.Supplier<BillingPaymentDocumentEntity> save) {
        storage.upload(document.getS3Key(), file.content(), file.contentType());
        try {
            return transaction.execute(status -> save.get());
        } catch (DataIntegrityViolationException e) {
            storage.discard(document.getS3Key());
            String cause = String.valueOf(e.getMostSpecificCause().getMessage());
            if (cause.contains(DUPLICATE_INDEX)) {
                throw error(HttpStatus.CONFLICT, "This file is already attached to the bill");
            }
            throw e;
        } catch (RuntimeException e) {
            storage.discard(document.getS3Key());
            throw e;
        }
    }

    private BillingPaymentDocumentEntity newDocument(User user, Long labId, Long billingId, ValidatedFile file) {
        BillingPaymentDocumentEntity document = new BillingPaymentDocumentEntity();
        document.setLabId(labId);
        document.setBillingId(billingId);
        // The client's file name is kept out of the S3 key: it can contain patient details
        document.setS3Key("labs/" + labId + "/billing/" + billingId + "/payment-documents/"
                + UUID.randomUUID() + "." + file.extension());
        document.setFileName(file.fileName());
        document.setContentType(file.contentType());
        document.setFileSize((long) file.content().length);
        document.setSha256(file.sha256());
        document.setUploadedBy(user.getUsername());
        return document;
    }

    private void requireAccess(User user, Long labId, Long billingId) {
        Lab lab = labRepository.findById(labId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Lab not found"));
        if (!labAccessableFilter.isLabAccessible(lab)) {
            throw error(HttpStatus.FORBIDDEN, "Lab is not accessible");
        }
        if (!userRepository.existsByIdAndLabsId(user.getId(), labId)) {
            throw error(HttpStatus.FORBIDDEN, "User is not a member of this lab");
        }
        // Same answer for "no such bill" and "another lab's bill", so ids cannot be probed
        if (!repository.billingBelongsToLab(billingId, labId)) {
            throw error(HttpStatus.NOT_FOUND, "Bill not found");
        }
    }

    private BillingPaymentDocumentEntity findActive(Long labId, Long billingId, Long documentId) {
        return repository.findByIdAndLabIdAndBillingIdAndDeletedAtIsNull(documentId, labId, billingId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Document not found"));
    }

    private void requireRoomFor(Long billingId, String sha256) {
        if (repository.existsByBillingIdAndSha256AndDeletedAtIsNull(billingId, sha256)) {
            throw error(HttpStatus.CONFLICT, "This file is already attached to the bill");
        }
        if (repository.countByBillingIdAndDeletedAtIsNull(billingId) >= MAX_DOCUMENTS_PER_BILLING) {
            throw error(HttpStatus.BAD_REQUEST,
                    "A bill can have at most " + MAX_DOCUMENTS_PER_BILLING + " payment documents");
        }
    }

    private ValidatedFile validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw error(HttpStatus.BAD_REQUEST, "File is empty");
        }
        if (file.getSize() > maxFileSizeBytes) {
            throw error(HttpStatus.PAYLOAD_TOO_LARGE,
                    "File must not be larger than " + (maxFileSizeBytes / (1024 * 1024)) + " MB");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read the uploaded file", e);
        }

        // Detected from the file signature; the client's content type and extension are not trusted
        String contentType;
        String extension;
        if (startsWith(content, 0xFF, 0xD8, 0xFF)) {
            contentType = "image/jpeg";
            extension = "jpg";
        } else if (startsWith(content, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            contentType = "image/png";
            extension = "png";
        } else if (startsWith(content, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
            contentType = "application/pdf";
            extension = "pdf";
        } else {
            throw error(HttpStatus.BAD_REQUEST, "Only JPG, PNG or PDF files are allowed");
        }

        return new ValidatedFile(cleanFileName(file.getOriginalFilename(), extension),
                content, contentType, extension, sha256(content));
    }

    private String cleanFileName(String original, String extension) {
        if (original == null || original.isBlank()) {
            return "payment." + extension;
        }
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "").trim();
        if (name.isEmpty()) {
            return "payment." + extension;
        }
        // Keep the end of long names, where the extension is
        return name.length() > MAX_FILE_NAME_LENGTH ? name.substring(name.length() - MAX_FILE_NAME_LENGTH) : name;
    }

    private static boolean startsWith(byte[] content, int... signature) {
        if (content.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((content[i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private BillingPaymentDocumentDTO toDto(BillingPaymentDocumentEntity document) {
        return BillingPaymentDocumentDTO.of(document,
                storage.viewUrl(document.getS3Key(), document.getFileName(), document.getContentType()));
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    private record ValidatedFile(String fileName, byte[] content, String contentType, String extension, String sha256) {
    }
}
