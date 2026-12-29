package tiameds.com.tiameds.dto.lab;

import tiameds.com.tiameds.entity.PatientPregnancyIdentityEntity;

import java.time.Instant;

/**
 * What the API returns. The full Aadhaar number is never sent back.
 *
 * @param documentUrl signed link that expires after a few minutes; null when no document is attached
 */
public record PregnancyIdentityDTO(
        Long patientId,
        String maskedAadhaar,
        String documentFileName,
        String documentContentType,
        Long documentFileSize,
        String documentUrl,
        String updatedBy,
        Instant updatedAt
) {

    public static PregnancyIdentityDTO of(PatientPregnancyIdentityEntity entity, String documentUrl) {
        return new PregnancyIdentityDTO(
                entity.getPatientId(),
                mask(entity.getAadhaarLast4()),
                entity.getDocumentFileName(),
                entity.getDocumentContentType(),
                entity.getDocumentFileSize(),
                documentUrl,
                entity.getUpdatedBy(),
                entity.getUpdatedAt());
    }

    public static String mask(String last4) {
        return "XXXX XXXX " + last4;
    }
}
