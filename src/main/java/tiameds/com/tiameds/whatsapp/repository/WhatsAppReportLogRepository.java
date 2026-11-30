package tiameds.com.tiameds.whatsapp.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import tiameds.com.tiameds.whatsapp.entity.WhatsAppReportLog;
import tiameds.com.tiameds.whatsapp.entity.WhatsAppSendStatus;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WhatsAppReportLogRepository extends JpaRepository<WhatsAppReportLog, Long> {

    List<WhatsAppReportLog> findByLabIdAndVisitIdOrderByCreatedAtDesc(Long labId, Long visitId);

    /**
     * Double-click / retry guard, per document: was this exact document (bill, report:<id>, content hash)
     * already sent - or is being sent - for this visit recently?
     */
    boolean existsByLabIdAndVisitIdAndDocumentKeyAndStatusInAndCreatedAtAfter(
            Long labId, Long visitId, String documentKey, Collection<WhatsAppSendStatus> statuses, LocalDateTime after);

    /**
     * Marks PENDING rows of this visit that are older than {@code before} as FAILED. A crash or restart in the
     * middle of a send leaves a PENDING row behind that would otherwise block that document forever
     * (see the unique partial index uq_lab_report_wa_pending_document).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update WhatsAppReportLog l set l.status = :failed, l.errorMessage = :message, l.updatedAt = :now "
            + "where l.labId = :labId and l.visitId = :visitId and l.status = :pending and l.createdAt < :before")
    int expireStalePending(@Param("labId") Long labId,
                           @Param("visitId") Long visitId,
                           @Param("before") LocalDateTime before,
                           @Param("now") LocalDateTime now,
                           @Param("pending") WhatsAppSendStatus pending,
                           @Param("failed") WhatsAppSendStatus failed,
                           @Param("message") String message);

    /** For attaching delivery receipts (webhook) later. */
    Optional<WhatsAppReportLog> findFirstByWhatsappMessageId(String whatsappMessageId);
}
