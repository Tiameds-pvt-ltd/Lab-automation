package tiameds.com.tiameds.services.lab;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.dto.lab.PregnancyIdentityDTO;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.PatientEntity;
import tiameds.com.tiameds.entity.PatientPregnancyIdentityEntity;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.PatientPregnancyIdentityRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.utils.AadhaarValidator;
import tiameds.com.tiameds.utils.EncryptionUtil;
import tiameds.com.tiameds.utils.LabAccessableFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Add / view / edit / delete of the Aadhaar number and optional Aadhaar scan of a pregnancy patient.
 *
 * S3 calls happen outside database transactions. A newly uploaded object is removed if the row cannot be
 * saved, and an old object is removed only after the change that drops it has committed.
 */
@Service
public class PatientPregnancyIdentityService {

    private static final int MAX_FILE_NAME_LENGTH = 200;
    private static final String CHANGED_ELSEWHERE =
            "These details were changed by someone else. Refresh and try again";

    private final PatientPregnancyIdentityRepository repository;
    private final LabRepository labRepository;
    private final UserRepository userRepository;
    private final LabAccessableFilter labAccessableFilter;
    private final PaymentDocumentStorage storage;
    private final EncryptionUtil encryptionUtil;
    private final TransactionTemplate transaction;
    private final long maxFileSizeBytes;

    public PatientPregnancyIdentityService(PatientPregnancyIdentityRepository repository,
                                           LabRepository labRepository,
                                           UserRepository userRepository,
                                           LabAccessableFilter labAccessableFilter,
                                           PaymentDocumentStorage storage,
                                           EncryptionUtil encryptionUtil,
                                           PlatformTransactionManager transactionManager,
                                           @Value("${patient.identity-document.max-size-bytes:5242880}") long maxFileSizeBytes) {
        this.repository = repository;
        this.labRepository = labRepository;
        this.userRepository = userRepository;
        this.labAccessableFilter = labAccessableFilter;
        this.storage = storage;
        this.encryptionUtil = encryptionUtil;
        this.transaction = new TransactionTemplate(transactionManager);
        this.maxFileSizeBytes = maxFileSizeBytes;
    }

    /** @return null when the patient has no pregnancy details */
    public PregnancyIdentityDTO get(User user, Long labId, Long patientId) {
        requireAccess(user, labId, patientId);
        return repository.findByLabIdAndPatientId(labId, patientId).map(this::toDto).orElse(null);
    }

    /** Adds the details, or changes the number of existing ones. */
    public PregnancyIdentityDTO save(User user, Long labId, Long patientId, String aadhaarNumber) {
        PatientEntity patient = requireAccess(user, labId, patientId);
        String digits = AadhaarValidator.normalize(aadhaarNumber);
        if (!digits.isEmpty() && !AadhaarValidator.isValid(digits)) {
            throw error(HttpStatus.BAD_REQUEST, "Enter a valid 12-digit Aadhaar number");
        }
        if ("male".equalsIgnoreCase(patient.getGender())) {
            throw error(HttpStatus.BAD_REQUEST, "Pregnancy details cannot be added to a male patient");
        }

        return toDto(commit(() -> {
            PatientPregnancyIdentityEntity identity = repository.findByLabIdAndPatientId(labId, patientId)
                    .orElseGet(() -> {
                        if (digits.isEmpty()) {
                            throw error(HttpStatus.BAD_REQUEST, "Aadhaar number is required for a pregnancy patient");
                        }
                        PatientPregnancyIdentityEntity created = new PatientPregnancyIdentityEntity();
                        created.setLabId(labId);
                        created.setPatientId(patientId);
                        created.setCreatedBy(user.getUsername());
                        return created;
                    });
            if (!digits.isEmpty()) {
                identity.setAadhaarEncrypted(encryptionUtil.encrypt(digits));
                identity.setAadhaarLast4(digits.substring(digits.length() - 4));
            }
            identity.setUpdatedBy(user.getUsername());
            return repository.saveAndFlush(identity);
        }));
    }

    /** Attaches the Aadhaar scan, replacing the previous one. */
    public PregnancyIdentityDTO uploadDocument(User user, Long labId, Long patientId, MultipartFile file) {
        requireAccess(user, labId, patientId);
        requireIdentity(labId, patientId);
        ValidatedFile validated = validate(file);

        // The client's file name is kept out of the S3 key: it can contain patient details
        String key = "labs/" + labId + "/patients/" + patientId + "/identity/"
                + UUID.randomUUID() + "." + validated.extension();
        storage.upload(key, validated.content(), validated.contentType());

        String[] previousKey = new String[1];
        PatientPregnancyIdentityEntity saved;
        try {
            saved = commit(() -> {
                PatientPregnancyIdentityEntity identity = requireIdentity(labId, patientId);
                previousKey[0] = identity.getDocumentS3Key();
                identity.setDocumentS3Key(key);
                identity.setDocumentFileName(validated.fileName());
                identity.setDocumentContentType(validated.contentType());
                identity.setDocumentFileSize((long) validated.content().length);
                identity.setUpdatedBy(user.getUsername());
                return repository.saveAndFlush(identity);
            });
        } catch (RuntimeException e) {
            storage.discard(key);
            throw e;
        }
        if (previousKey[0] != null) {
            storage.discard(previousKey[0]);
        }
        return toDto(saved);
    }

    public PregnancyIdentityDTO deleteDocument(User user, Long labId, Long patientId) {
        requireAccess(user, labId, patientId);
        String[] previousKey = new String[1];
        PatientPregnancyIdentityEntity saved = commit(() -> {
            PatientPregnancyIdentityEntity identity = requireIdentity(labId, patientId);
            if (identity.getDocumentS3Key() == null) {
                throw error(HttpStatus.NOT_FOUND, "No Aadhaar document is attached");
            }
            previousKey[0] = identity.getDocumentS3Key();
            identity.setDocumentS3Key(null);
            identity.setDocumentFileName(null);
            identity.setDocumentContentType(null);
            identity.setDocumentFileSize(null);
            identity.setUpdatedBy(user.getUsername());
            return repository.saveAndFlush(identity);
        });
        storage.discard(previousKey[0]);
        return toDto(saved);
    }

    /** Removes the number and the scan for good. */
    public void delete(User user, Long labId, Long patientId) {
        requireAccess(user, labId, patientId);
        String[] previousKey = new String[1];
        commit(() -> {
            PatientPregnancyIdentityEntity identity = requireIdentity(labId, patientId);
            previousKey[0] = identity.getDocumentS3Key();
            repository.delete(identity);
            repository.flush();
            return identity;
        });
        if (previousKey[0] != null) {
            storage.discard(previousKey[0]);
        }
    }

    private <T> T commit(Supplier<T> work) {
        try {
            return transaction.execute(status -> work.get());
        } catch (DataIntegrityViolationException | OptimisticLockingFailureException e) {
            throw error(HttpStatus.CONFLICT, CHANGED_ELSEWHERE);
        }
    }

    private PatientEntity requireAccess(User user, Long labId, Long patientId) {
        Lab lab = labRepository.findById(labId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Lab not found"));
        if (!labAccessableFilter.isLabAccessible(lab)) {
            throw error(HttpStatus.FORBIDDEN, "Lab is not accessible");
        }
        if (!userRepository.existsByIdAndLabsId(user.getId(), labId)) {
            throw error(HttpStatus.FORBIDDEN, "User is not a member of this lab");
        }
        // Same answer for "no such patient" and "another lab's patient", so ids cannot be probed
        return repository.findPatientOfLab(patientId, labId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Patient not found"));
    }

    private PatientPregnancyIdentityEntity requireIdentity(Long labId, Long patientId) {
        return repository.findByLabIdAndPatientId(labId, patientId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Pregnancy details not found. Save the Aadhaar number first"));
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
        if (startsWith(content, 0xFF, 0xD8, 0xFF)) {
            return new ValidatedFile(cleanFileName(file, "jpg"), content, "image/jpeg", "jpg");
        }
        if (startsWith(content, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return new ValidatedFile(cleanFileName(file, "png"), content, "image/png", "png");
        }
        if (startsWith(content, 0x25, 0x50, 0x44, 0x46, 0x2D)) {
            return new ValidatedFile(cleanFileName(file, "pdf"), content, "application/pdf", "pdf");
        }
        throw error(HttpStatus.BAD_REQUEST, "Only JPG, PNG or PDF files are allowed");
    }

    private String cleanFileName(MultipartFile file, String extension) {
        String original = file.getOriginalFilename();
        String name = original == null ? "" : original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "").trim();
        if (name.isEmpty()) {
            return "aadhaar." + extension;
        }
        // Keep the end of long names, where the extension is
        return name.length() > MAX_FILE_NAME_LENGTH ? name.substring(name.length() - MAX_FILE_NAME_LENGTH) : name;
    }

    private static boolean startsWith(byte[] content, int... signature) {
        return content.length >= signature.length
                && Arrays.equals(Arrays.copyOf(content, signature.length), toBytes(signature));
    }

    private static byte[] toBytes(int[] values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return bytes;
    }

    private PregnancyIdentityDTO toDto(PatientPregnancyIdentityEntity identity) {
        String url = identity.getDocumentS3Key() == null ? null : storage.viewUrl(
                identity.getDocumentS3Key(), identity.getDocumentFileName(), identity.getDocumentContentType());
        return PregnancyIdentityDTO.of(identity, url);
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    private record ValidatedFile(String fileName, byte[] content, String contentType, String extension) {
    }
}
