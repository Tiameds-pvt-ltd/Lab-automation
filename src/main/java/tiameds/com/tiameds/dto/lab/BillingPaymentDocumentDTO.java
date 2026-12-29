package tiameds.com.tiameds.dto.lab;

import tiameds.com.tiameds.entity.BillingPaymentDocumentEntity;

import java.time.Instant;

/**
 * @param url short-lived signed link to view / download the file; fetch the document again once it expires
 */
public record BillingPaymentDocumentDTO(
        Long id,
        Long billingId,
        Long transactionId,
        String fileName,
        String contentType,
        Long fileSize,
        String url,
        String uploadedBy,
        Instant createdAt
) {
    public static BillingPaymentDocumentDTO of(BillingPaymentDocumentEntity document, String url) {
        return new BillingPaymentDocumentDTO(
                document.getId(),
                document.getBillingId(),
                document.getTransactionId(),
                document.getFileName(),
                document.getContentType(),
                document.getFileSize(),
                url,
                document.getUploadedBy(),
                document.getCreatedAt());
    }
}
