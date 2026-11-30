package tiameds.com.tiameds.whatsapp.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.PatientEntity;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.entity.VisitEntity;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.whatsapp.client.AwsWhatsAppClient;
import tiameds.com.tiameds.whatsapp.client.WhatsAppApiException;
import tiameds.com.tiameds.whatsapp.config.WhatsAppProperties;
import tiameds.com.tiameds.whatsapp.entity.WhatsAppReportLog;
import tiameds.com.tiameds.whatsapp.entity.WhatsAppSendStatus;
import tiameds.com.tiameds.whatsapp.repository.WhatsAppReportLogRepository;
import tiameds.com.tiameds.whatsapp.repository.WhatsAppVisitLookupRepository;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Sends a visit's documents (lab report or bill PDFs) to the patient on WhatsApp.
 *
 * The PDF is produced by the frontend (the backend only stores report JSON), so it arrives as an upload.
 * Flow per document: validate -> log PENDING -> PDF to private S3 -> PostWhatsAppMessageMedia (mediaId)
 * -> SendWhatsAppMessage (approved document-header template) -> log SENT, or FAILED with the reason.
 * Deliberately NOT @Transactional: no DB transaction is held open across network calls, and the log row
 * must survive a failure.
 *
 * Duplicate protection is per DOCUMENT (see {@code document_key}), not per visit: a bill followed by a report,
 * or report 1 followed by report 2, is never blocked - only a true repeat of the same document is.
 */
@Service
public class WhatsAppReportService {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppReportService.class);
    private static final int DUPLICATE_GUARD_SECONDS = 60;
    /** A PENDING row older than this was abandoned (crash / restart mid-send) and no longer blocks anything. */
    private static final int STALE_PENDING_MINUTES = 5;
    private static final int MAX_FILES_PER_REQUEST = 10;
    private static final Set<WhatsAppSendStatus> GUARDED_STATUSES = Set.of(WhatsAppSendStatus.PENDING, WhatsAppSendStatus.SENT);
    private static final Pattern DOCUMENT_KEY_PATTERN = Pattern.compile("[A-Za-z0-9:_.\\-]{1,100}");

    /** What is being sent; decides the template and the default file name. */
    public enum DocumentType {
        REPORT, BILL;

        public static DocumentType parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return REPORT;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "report" -> REPORT;
                case "bill" -> BILL;
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "type must be 'bill' or 'report'");
            };
        }
    }

    private final WhatsAppProperties props;
    private final AwsWhatsAppClient client;
    private final WhatsAppVisitLookupRepository visitLookup;
    private final WhatsAppReportLogRepository logRepository;
    private final LabRepository labRepository;

    public WhatsAppReportService(WhatsAppProperties props,
                                 AwsWhatsAppClient client,
                                 WhatsAppVisitLookupRepository visitLookup,
                                 WhatsAppReportLogRepository logRepository,
                                 LabRepository labRepository) {
        this.props = props;
        this.client = client;
        this.visitLookup = visitLookup;
        this.logRepository = logRepository;
        this.labRepository = labRepository;
    }

    public WhatsAppReportLog sendVisitReport(Long labId, Long visitId, MultipartFile file, User sender) {
        return sendVisitReports(labId, visitId, List.of(file), sender).get(0);
    }

    public List<WhatsAppReportLog> sendVisitReports(Long labId, Long visitId, List<MultipartFile> files, User sender) {
        return sendVisitReports(labId, visitId, files, sender, DocumentType.REPORT, null);
    }

    /**
     * Sends several PDFs of one visit, each as its own WhatsApp message with its own log row.
     * Every file is validated before anything is sent. The duplicate guard is checked per document before
     * anything is sent too, so a repeat rejects the request without sending half of it.
     *
     * @param type          bill or report: picks the template and the default file name
     * @param documentKeys  optional, one per file (same order): "bill", "report:<id>", ... When absent the key is
     *                      "bill" (a single bill) or a SHA-256 of the PDF bytes.
     */
    public List<WhatsAppReportLog> sendVisitReports(Long labId, Long visitId, List<MultipartFile> files, User sender,
                                                    DocumentType type, List<String> documentKeys) {
        if (!props.isUsable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "WhatsApp report delivery is not enabled or not fully configured");
        }
        if (files == null || files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "PDF file is required");
        }
        if (files.size() > MAX_FILES_PER_REQUEST) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "At most " + MAX_FILES_PER_REQUEST + " documents can be sent at a time");
        }
        DocumentType docType = type == null ? DocumentType.REPORT : type;
        List<byte[]> pdfs = files.stream().map(this::readAndValidatePdf).toList();
        List<String> keys = resolveDocumentKeys(pdfs, documentKeys, docType);

        VisitEntity visit = visitLookup.findVisitInLab(visitId, labId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Visit not found in this lab"));
        PatientEntity patient = visit.getPatient();
        String phone = normalizePhone(patient.getPhone());

        // A crash mid-send leaves a PENDING row that would block that document: expire those first.
        LocalDateTime now = LocalDateTime.now();
        logRepository.expireStalePending(labId, visitId, now.minusMinutes(STALE_PENDING_MINUTES), now,
                WhatsAppSendStatus.PENDING, WhatsAppSendStatus.FAILED,
                "Timed out before WhatsApp accepted the message");

        LocalDateTime since = now.minusSeconds(DUPLICATE_GUARD_SECONDS);
        for (int i = 0; i < keys.size(); i++) {
            if (logRepository.existsByLabIdAndVisitIdAndDocumentKeyAndStatusInAndCreatedAtAfter(
                    labId, visitId, keys.get(i), GUARDED_STATUSES, since)) {
                throw duplicateDocument(files.get(i), files.size() > 1);
            }
        }

        String labName = labRepository.findById(labId).map(Lab::getName).orElse("Laboratory");
        String reportRef = visit.getVisitCode() != null && !visit.getVisitCode().isBlank()
                ? visit.getVisitCode() : "VISIT-" + visit.getVisitId();
        String patientName = ((patient.getFirstName() == null ? "" : patient.getFirstName()) + " "
                + (patient.getLastName() == null ? "" : patient.getLastName())).trim();
        String templateName = props.templateFor(docType == DocumentType.BILL);

        List<WhatsAppReportLog> results = new ArrayList<>();
        for (int i = 0; i < pdfs.size(); i++) {
            String fileName = resolveFileName(files.get(i), docType, reportRef, i, pdfs.size());
            results.add(sendOne(labId, visitId, patient, phone, patientName, reportRef, labName,
                    templateName, keys.get(i), fileName, pdfs.get(i), sender));
        }
        return results;
    }

    private WhatsAppReportLog sendOne(Long labId, Long visitId, PatientEntity patient, String phone,
                                      String patientName, String reportRef, String labName,
                                      String templateName, String documentKey, String fileName,
                                      byte[] pdf, User sender) {
        String s3Key = props.getS3Prefix() + labId + "/" + visitId + "/" + UUID.randomUUID() + "-"
                + fileName.replace(' ', '_');

        WhatsAppReportLog entry = new WhatsAppReportLog();
        entry.setLabId(labId);
        entry.setVisitId(visitId);
        entry.setPatientId(patient.getPatientId());
        entry.setPhoneNumber(phone);
        entry.setTemplateName(templateName);
        entry.setDocumentKey(documentKey);
        entry.setFileName(fileName);
        entry.setS3Key(s3Key);
        entry.setStatus(WhatsAppSendStatus.PENDING);
        entry.setSentByUserId(sender.getId());
        entry.setSentByUsername(sender.getUsername());
        try {
            entry = logRepository.save(entry);
        } catch (DataIntegrityViolationException e) {
            // Lost the race: another request inserted the PENDING row for this very document a moment ago
            // (unique partial index uq_lab_report_wa_pending_document). Report it on this file's own row.
            log.info("WhatsApp send skipped, same document already in flight: labId={}, visitId={}, key={}",
                    labId, visitId, documentKey);
            entry.setStatus(WhatsAppSendStatus.FAILED);
            entry.setErrorMessage("This document is already being sent. Please wait a minute before sending it again");
            return entry; // not persisted: the winning request owns the row
        }

        try {
            client.uploadPdf(s3Key, pdf);
            String mediaId = client.postMediaFromS3(s3Key);
            entry.setMediaId(mediaId);
            String messageId = client.sendReportTemplate(templateName, phone, patientName, reportRef, labName,
                    mediaId, fileName);
            entry.setWhatsappMessageId(messageId);
            entry.setStatus(WhatsAppSendStatus.SENT);
            entry.setSentAt(LocalDateTime.now());
            log.info("WhatsApp document sent: logId={}, labId={}, visitId={}", entry.getId(), labId, visitId);
        } catch (WhatsAppApiException e) {
            entry.setStatus(WhatsAppSendStatus.FAILED);
            entry.setErrorMessage(truncate(e.getMessage(), 1000));
            log.warn("WhatsApp document failed: logId={}, labId={}, visitId={}, reason={}",
                    entry.getId(), labId, visitId, e.getMessage());
        } catch (RuntimeException e) {
            // Never let one file abort the rest of the request or strand its row in PENDING.
            entry.setStatus(WhatsAppSendStatus.FAILED);
            entry.setErrorMessage("Unexpected error: " + e.getClass().getSimpleName());
            log.error("WhatsApp document failed unexpectedly: logId={}, labId={}, visitId={}",
                    entry.getId(), labId, visitId, e);
        }
        return logRepository.save(entry);
    }

    public List<WhatsAppReportLog> history(Long labId, Long visitId) {
        visitLookup.findVisitInLab(visitId, labId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Visit not found in this lab"));
        return logRepository.findByLabIdAndVisitIdOrderByCreatedAtDesc(labId, visitId);
    }

    // ---- document identity -------------------------------------------------------------------------------

    /**
     * One key per file: the caller's key when given ("bill", "report:<id>", ...), else "bill" for a single bill,
     * else a SHA-256 of the PDF bytes. Keys must be unique within the request.
     */
    private List<String> resolveDocumentKeys(List<byte[]> pdfs, List<String> provided, DocumentType type) {
        List<String> given = provided == null ? List.of()
                : provided.stream().filter(k -> k != null && !k.isBlank()).map(String::trim).toList();
        if (!given.isEmpty() && given.size() != pdfs.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "documentKey must be given once per file (" + pdfs.size() + " expected, " + given.size() + " received)");
        }
        List<String> keys = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < pdfs.size(); i++) {
            String key;
            if (!given.isEmpty()) {
                key = given.get(i);
                if (!DOCUMENT_KEY_PATTERN.matcher(key).matches()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "documentKey may only contain letters, digits and : _ . - (max 100 characters)");
                }
            } else if (type == DocumentType.BILL && pdfs.size() == 1) {
                key = "bill";
            } else {
                key = "sha256:" + sha256Hex(pdfs.get(i));
            }
            if (!seen.add(key)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "The same document was attached more than once");
            }
            keys.add(key);
        }
        return keys;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e); // mandated by the JDK spec
        }
    }

    private ResponseStatusException duplicateDocument(MultipartFile file, boolean several) {
        String which = several && file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank()
                ? "\"" + sanitizeFileName(file.getOriginalFilename()) + "\" " : "This document ";
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                which + "was just sent for this visit. Please wait a minute before sending it again");
    }

    // ---- file name -----------------------------------------------------------------------------------------

    /**
     * The uploaded file's own name when it has a usable one (so a bill shows up as the bill the desk made),
     * otherwise Lab-Report-<ref>.pdf / Bill-<ref>.pdf (with -1, -2... when several files share the default).
     */
    private String resolveFileName(MultipartFile file, DocumentType type, String reportRef, int index, int total) {
        String fromUpload = sanitizeFileName(file.getOriginalFilename());
        if (!fromUpload.isEmpty()) {
            return fromUpload;
        }
        String base = (type == DocumentType.BILL ? "Bill-" : "Lab-Report-") + reportRef.replaceAll("[^a-zA-Z0-9._-]", "_");
        return total == 1 ? base + ".pdf" : base + "-" + (index + 1) + ".pdf";
    }

    /** Strips any path, keeps letters/digits/space . _ -, forces a .pdf extension. Empty if nothing usable is left. */
    static String sanitizeFileName(String original) {
        if (original == null) {
            return "";
        }
        String name = original.substring(Math.max(original.lastIndexOf('/'), original.lastIndexOf('\\')) + 1);
        boolean hadPdfExtension = name.toLowerCase(Locale.ROOT).endsWith(".pdf");
        if (hadPdfExtension) {
            name = name.substring(0, name.length() - 4);
        }
        name = name.replaceAll("[^a-zA-Z0-9._ -]", "_").replaceAll(" {2,}", " ").trim();
        if (name.length() > 100) {
            name = name.substring(0, 100).trim();
        }
        // nothing meaningful left (empty, or only separators/underscores)
        if (name.replaceAll("[._ -]", "").isEmpty()) {
            return "";
        }
        return name + ".pdf";
    }

    // ---- validation ----------------------------------------------------------------------------------------

    private byte[] readAndValidatePdf(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "PDF file is required");
        }
        if (file.getSize() > props.getMaxPdfBytes()) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "PDF is too large");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not read the uploaded file");
        }
        // check the real content, not just the client-supplied content type
        boolean looksLikePdf = bytes.length > 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D'
                && bytes[3] == 'F' && bytes[4] == '-';
        if (!looksLikePdf) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only PDF files are allowed");
        }
        return bytes;
    }

    /** Returns the number in E.164 form (+<country><number>) or rejects it. */
    String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Patient has no phone number");
        }
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.startsWith("00")) {
            digits = digits.substring(2);
        }
        if (digits.length() == 11 && digits.startsWith("0")) {
            digits = digits.substring(1);
        }
        if (digits.length() == 10) {
            digits = props.getDefaultCountryCode() + digits;
        }
        if (digits.length() < 11 || digits.length() > 15) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Patient phone number is not valid for WhatsApp");
        }
        return "+" + digits;
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }
}
