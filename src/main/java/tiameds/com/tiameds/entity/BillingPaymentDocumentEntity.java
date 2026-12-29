package tiameds.com.tiameds.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;

/**
 * A payment proof file attached to a bill. Soft-deleted only ({@link #deletedAt}).
 * Plain id columns instead of relations so existing billing entities stay untouched.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "billing_payment_document")
public class BillingPaymentDocumentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "lab_id", nullable = false, updatable = false)
    private Long labId;

    @Column(name = "billing_id", nullable = false, updatable = false)
    private Long billingId;

    @Column(name = "transaction_id", updatable = false)
    private Long transactionId;

    @Column(name = "replaces_document_id", updatable = false)
    private Long replacesDocumentId;

    @Column(name = "s3_key", nullable = false, updatable = false, length = 512)
    private String s3Key;

    @Column(name = "file_name", nullable = false, updatable = false, length = 255)
    private String fileName;

    @Column(name = "content_type", nullable = false, updatable = false, length = 100)
    private String contentType;

    @Column(name = "file_size", nullable = false, updatable = false)
    private Long fileSize;

    @Column(name = "sha256", nullable = false, updatable = false, length = 64)
    private String sha256;

    @Column(name = "uploaded_by", nullable = false, updatable = false)
    private String uploadedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "deleted_by")
    private String deletedBy;
}
