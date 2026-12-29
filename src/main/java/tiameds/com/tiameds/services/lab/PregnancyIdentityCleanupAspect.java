package tiameds.com.tiameds.services.lab;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tiameds.com.tiameds.repository.PatientPregnancyIdentityRepository;

import java.util.List;

/**
 * Removes a deleted patient's Aadhaar scan from S3, without changing PatientService. The database row goes
 * with the patient through ON DELETE CASCADE; the file has to be removed here.
 */
@Slf4j
@Aspect
@Component
public class PregnancyIdentityCleanupAspect {

    private final PatientPregnancyIdentityRepository repository;
    private final PaymentDocumentStorage storage;

    public PregnancyIdentityCleanupAspect(PatientPregnancyIdentityRepository repository,
                                          PaymentDocumentStorage storage) {
        this.repository = repository;
        this.storage = storage;
    }

    @Around("execution(public * tiameds.com.tiameds.services.lab.PatientService.deletePatient(..)) "
            + "&& args(patientId, labId)")
    public Object removeDocumentsOfDeletedPatient(ProceedingJoinPoint pjp, Long patientId, Long labId)
            throws Throwable {
        List<String> keys = repository.findDocumentKeysByPatientId(patientId);
        // Throws if the patient is not of this lab, in which case nothing is removed
        Object result = pjp.proceed();
        if (keys.isEmpty()) {
            return result;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // Only once the delete is committed: a rolled back delete must keep the file
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    keys.forEach(storage::discard);
                }
            });
        } else {
            keys.forEach(storage::discard);
        }
        return result;
    }
}
