package tiameds.com.tiameds.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tiameds.com.tiameds.entity.BillingPaymentDocumentEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BillingPaymentDocumentRepository extends JpaRepository<BillingPaymentDocumentEntity, Long> {

    List<BillingPaymentDocumentEntity> findByLabIdAndBillingIdAndDeletedAtIsNullOrderByIdAsc(Long labId, Long billingId);

    Optional<BillingPaymentDocumentEntity> findByIdAndLabIdAndBillingIdAndDeletedAtIsNull(Long id, Long labId, Long billingId);

    long countByBillingIdAndDeletedAtIsNull(Long billingId);

    boolean existsByBillingIdAndSha256AndDeletedAtIsNull(Long billingId, String sha256);

    @Query("SELECT COUNT(b) > 0 FROM BillingEntity b JOIN b.labs l WHERE b.id = :billingId AND l.id = :labId")
    boolean billingBelongsToLab(@Param("billingId") Long billingId, @Param("labId") Long labId);

    @Query("SELECT COUNT(t) > 0 FROM TransactionEntity t WHERE t.id = :transactionId AND t.billing.id = :billingId")
    boolean transactionBelongsToBilling(@Param("transactionId") Long transactionId, @Param("billingId") Long billingId);

    /**
     * Returns 0 if the document is already deleted, so two concurrent replace / delete calls cannot both succeed.
     */
    @Modifying
    @Query("UPDATE BillingPaymentDocumentEntity d SET d.deletedAt = :deletedAt, d.deletedBy = :deletedBy " +
            "WHERE d.id = :id AND d.labId = :labId AND d.billingId = :billingId AND d.deletedAt IS NULL")
    int softDelete(@Param("id") Long id,
                   @Param("labId") Long labId,
                   @Param("billingId") Long billingId,
                   @Param("deletedAt") Instant deletedAt,
                   @Param("deletedBy") String deletedBy);
}
