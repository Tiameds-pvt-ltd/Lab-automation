package tiameds.com.tiameds.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import tiameds.com.tiameds.entity.PatientEntity;
import tiameds.com.tiameds.entity.PatientPregnancyIdentityEntity;

import java.util.List;
import java.util.Optional;

@Repository
public interface PatientPregnancyIdentityRepository extends JpaRepository<PatientPregnancyIdentityEntity, Long> {

    Optional<PatientPregnancyIdentityEntity> findByLabIdAndPatientId(Long labId, Long patientId);

    @Query("select p from PatientEntity p join p.labs l where p.patientId = :patientId and l.id = :labId")
    Optional<PatientEntity> findPatientOfLab(@Param("patientId") Long patientId, @Param("labId") Long labId);

    /** Keys only, so no entity enters the persistence context while the patient is being deleted. */
    @Query("select i.documentS3Key from PatientPregnancyIdentityEntity i "
            + "where i.patientId = :patientId and i.documentS3Key is not null")
    List<String> findDocumentKeysByPatientId(@Param("patientId") Long patientId);
}
