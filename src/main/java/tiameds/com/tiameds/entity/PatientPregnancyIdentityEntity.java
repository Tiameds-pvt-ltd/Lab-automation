package tiameds.com.tiameds.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/**
 * Aadhaar details of a pregnancy patient. Deliberately not mapped as a relation of {@link PatientEntity},
 * so it is never loaded or serialised together with the patient.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "patient_pregnancy_identity",
        uniqueConstraints = @UniqueConstraint(name = "uq_patient_pregnancy_identity",
                columnNames = {"lab_id", "patient_id"}))
public class PatientPregnancyIdentityEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "lab_id", nullable = false, updatable = false)
    private Long labId;

    @Column(name = "patient_id", nullable = false, updatable = false)
    private Long patientId;

    @Column(name = "aadhaar_encrypted", nullable = false)
    private String aadhaarEncrypted;

    @Column(name = "aadhaar_last4", nullable = false, length = 4)
    private String aadhaarLast4;

    @Column(name = "document_s3_key", length = 512)
    private String documentS3Key;

    @Column(name = "document_file_name")
    private String documentFileName;

    @Column(name = "document_content_type", length = 100)
    private String documentContentType;

    @Column(name = "document_file_size")
    private Long documentFileSize;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;
}
