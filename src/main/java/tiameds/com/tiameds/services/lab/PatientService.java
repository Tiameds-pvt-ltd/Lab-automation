package tiameds.com.tiameds.services.lab;

import jakarta.persistence.EntityNotFoundException;
import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tiameds.com.tiameds.dto.lab.*;
import tiameds.com.tiameds.dto.visits.BillDTO;
import tiameds.com.tiameds.dto.visits.BillDtoDue;
import tiameds.com.tiameds.entity.*;
import tiameds.com.tiameds.repository.*;
import tiameds.com.tiameds.utils.ApiResponseHelper;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
public class PatientService {
    private final LabRepository labRepository;
    private final TestRepository testRepository;
    private final HealthPackageRepository healthPackageRepository;
    private final PatientRepository patientRepository;
    private final DoctorRepository doctorRepository;
    private final HealthPackageRepository packageRepository;
    private final InsuranceRepository insuranceRepository;


    @Autowired
    private final BillingRepository billingRepository;
    private final TestDiscountRepository testDiscountRepository;
    private final VisitRepository visitRepository;
    private final BillingManagementService billingManagementService;
    private final SequenceGeneratorService sequenceGeneratorService;
    private final ApplicationEventPublisher eventPublisher;

    private static final Set<String> ALLOWED_PATIENT_TITLES = Set.of("Mr.", "Mrs.", "Ms.", "M/S", "Kumari", "Baby of");

    public PatientService(LabRepository labRepository,
                          TestRepository testRepository,
                          HealthPackageRepository healthPackageRepository,
                          PatientRepository patientRepository,
                          DoctorRepository doctorRepository,
                          HealthPackageRepository packageRepository,
                          InsuranceRepository insuranceRepository,
                          BillingRepository billingRepository,
                          TestDiscountRepository testDiscountRepository,
                          VisitRepository visitRepository,
                          BillingManagementService billingManagementService,
                          SequenceGeneratorService sequenceGeneratorService,
                          ApplicationEventPublisher eventPublisher
    ) {
        this.labRepository = labRepository;
        this.testRepository = testRepository;
        this.healthPackageRepository = healthPackageRepository;
        this.patientRepository = patientRepository;
        this.doctorRepository = doctorRepository;
        this.packageRepository = packageRepository;
        this.insuranceRepository = insuranceRepository;
        this.billingRepository = billingRepository;
        this.testDiscountRepository = testDiscountRepository;
        this.visitRepository = visitRepository;
        this.billingManagementService = billingManagementService;
        this.sequenceGeneratorService = sequenceGeneratorService;
        this.eventPublisher = eventPublisher;
    }


    public List<PatientDTO> getAllPatientsByLabId(Long labId) {
        return patientRepository.findAllByLabsId(labId).stream()
                .map(this::convertToPatientDTO)
                .collect(Collectors.toList());
    }

    public Object getPatientById(Long patientId, Long labId) {
        Optional<Lab> lab = labRepository.findById(labId);
        if (lab.isEmpty()) {
            return ApiResponseHelper.errorResponse("Lab not found", HttpStatus.NOT_FOUND);
        }
        Optional<PatientEntity> patient = patientRepository.findById(patientId);
        if (patient.isEmpty() || !patient.get().getLabs().contains(lab.get())) {
            return ApiResponseHelper.errorResponse("Patient not found for the specified lab", HttpStatus.NOT_FOUND);
        }
        return convertToPatientDTO(patient.get());
    }


    @Transactional
    public void updatePatient(Long patientId, Long labId, PatientDTO patientDTO, String currentUser) {
        Lab lab = labRepository.findById(labId)
                .orElseThrow(() -> new RuntimeException("Lab not found"));
        PatientEntity patientEntity = patientRepository.findById(patientId)
                .filter(patient -> patient.getLabs().stream()
                        .anyMatch(existingLab -> Objects.equals(existingLab.getId(), labId)))
                .orElseThrow(() -> new RuntimeException("Patient not found for the specified lab"));
        updatePatientEntityFromDTO(patientEntity, patientDTO, String.valueOf(currentUser));
        patientEntity.getLabs().clear();
        patientEntity.getLabs().add(lab);
        patientRepository.save(patientEntity);
    }

    @Transactional
    public void deletePatient(Long patientId, Long labId) {
        Lab lab = labRepository.findById(labId)
                .orElseThrow(() -> new RuntimeException("Lab not found"));
        PatientEntity patientEntity = patientRepository.findById(patientId)
                .filter(patient -> patient.getLabs().stream()
                        .anyMatch(existingLab -> Objects.equals(existingLab.getId(), labId)))
                .orElseThrow(() -> new RuntimeException("Patient not found for the specified lab"));
        patientRepository.delete(patientEntity);
    }

    public Optional<PatientEntity> findByPhoneAndFirstNameAndLabsId(String phone, String firstName, long id) {
        return patientRepository.findByPhoneAndFirstNameAndLabsId(phone, firstName, id);
    }

    public Optional<PatientEntity> findByPhoneAndFullNameAndLabsId(String phone, String firstName, String lastName, long id) {
        return patientRepository.findByPhoneAndFirstNameAndLastNameAndLabsId(phone, firstName, lastName, id);
    }

    @Transactional(rollbackOn = Exception.class)
    public PatientDTO savePatientWithDetails(Lab lab, PatientDTO patientDTO, String currentUser) {
        try {
            normalizeAndValidateTitle(patientDTO);
            Optional<PatientEntity> existingPatient = findByPhoneAndFullNameAndLabsId(
                    patientDTO.getPhone(),
                    patientDTO.getFirstName(),
                    patientDTO.getLastName(),
                    lab.getId()
            );
            if (existingPatient.isPresent()) {
                return addVisitAndBillingToExistingPatient(lab, patientDTO, existingPatient.get(), currentUser);
            }

            PatientEntity patient = mapPatientDTOToEntity(patientDTO, currentUser);
            
            // Generate unique patient code using sequence generator
            // Example: PAT1-00001, PAT1-00002, etc. (includes lab ID for global uniqueness)
            String patientCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.PATIENT);
            patient.setPatientCode(patientCode);
            
            Optional<PatientEntity> guardian = patientRepository.findFirstByPhoneOrderByPatientIdAsc(patientDTO.getPhone());
            guardian.ifPresent(patient::setGuardian);
            patient.getLabs().add(lab);

            // Save the patient on its own first, before touching patient.visits. Cascading a
            // brand-new @OneToMany child (visit) in the SAME flush as the parent's own
            // IDENTITY-generated insert causes Hibernate to lose the just-generated patient_id
            // on the in-memory entity (patient.getId() comes back null even though the INSERT
            // itself succeeds and returns a real id) - a known Hibernate IDENTITY + Set-cascade
            // timing issue. Saving the patient first guarantees it has a real, already-flushed
            // id before the visit is ever attached.
            PatientEntity savedPatient = patientRepository.save(patient);

            if (patientDTO.getVisit() != null) {
                VisitEntity visit = mapVisitDTOToEntity(patientDTO.getVisit(), lab, currentUser);
                visit.setPatient(savedPatient);
                savedPatient.getVisits().add(visit);
                // Save the visit directly rather than re-saving savedPatient: since savedPatient
                // already has a non-null id, patientRepository.save(savedPatient) would route
                // through EntityManager.merge() (Spring Data picks persist() vs merge() based on
                // whether the id is null), which returns a *different* copy of the entity graph -
                // and that merged copy's id came back null here too, for the same underlying
                // Hibernate IDENTITY/cascade timing reason. Saving the (still-transient) visit
                // directly avoids merging the patient at all.
                visitRepository.save(visit);
                visitRepository.snapshotTestNameAndPrice(visit.getVisitCode());
            }
            return new PatientDTO(savedPatient);
        } catch (Exception e) {
//            log.error("Error saving patient with details", e);
            throw new RuntimeException("Failed to save patient: " + e.getMessage(), e);
        }
    }

    @Transactional(rollbackOn = Exception.class)
    public PatientDTO addVisitAndBillingToExistingPatient(Lab lab, PatientDTO patientDTO, PatientEntity existingPatient, String currentUser) {
        normalizeAndValidateTitle(patientDTO);
        if (patientDTO.getTitle() != null) existingPatient.setTitle(patientDTO.getTitle());
        if (patientDTO.getEmail() != null) existingPatient.setEmail(patientDTO.getEmail());
        VisitEntity visit = null;
        if (patientDTO.getVisit() != null) {
            visit = mapVisitDTOToEntity(patientDTO.getVisit(), lab, currentUser);
            visit.setPatient(existingPatient);
            existingPatient.getVisits().add(visit);
        }
        patientRepository.save(existingPatient);
        if (visit != null) {
            // Looked up by visit code: existingPatient may be detached, so save() merges and
            // the local visit instance can end up without an id.
            visitRepository.snapshotTestNameAndPrice(visit.getVisitCode());
        }
        if (visit != null && visit.getCreatedAt() != null) {
            eventPublisher.publishEvent(new RollupRecomputeEvent(lab.getId(), visit.getCreatedAt().atZone(ZoneId.systemDefault()).toLocalDate()));
        }
        return new PatientDTO(existingPatient);
    }

    private PatientDTO convertToPatientDTO(PatientEntity patient) {
        PatientDTO patientDTO = new PatientDTO();
        patientDTO.setId(patient.getPatientId());
        patientDTO.setTitle(patient.getTitle());
        patientDTO.setFirstName(patient.getFirstName());
        patientDTO.setLastName(patient.getLastName());
        patientDTO.setEmail(patient.getEmail());
        patientDTO.setPhone(patient.getPhone());
        patientDTO.setAddress(patient.getAddress());
        patientDTO.setCity(patient.getCity());
        patientDTO.setState(patient.getState());
        patientDTO.setZip(patient.getZip());
        patientDTO.setBloodGroup(patient.getBloodGroup());
        patientDTO.setDateOfBirth(patient.getDateOfBirth());
        patientDTO.setAge(patient.getAge());

        patientDTO.setGender(patient.getGender());
        patientDTO.setRegisteredAt(patient.getCreatedAt());
        return patientDTO;
    }

    private void updatePatientEntityFromDTO(PatientEntity entity, PatientDTO dto, String currentUser) {
        normalizeAndValidateTitle(dto);
        entity.setTitle(dto.getTitle());
        entity.setFirstName(dto.getFirstName());
        entity.setLastName(dto.getLastName());
        entity.setEmail(dto.getEmail());
        entity.setPhone(dto.getPhone());
        entity.setAddress(dto.getAddress());
        entity.setCity(dto.getCity());
        entity.setState(dto.getState());
        entity.setZip(dto.getZip());
        entity.setBloodGroup(dto.getBloodGroup());
        entity.setDateOfBirth(dto.getDateOfBirth());
        entity.setAge(dto.getAge());
        entity.setCreatedBy(currentUser);
    }

    private void normalizeAndValidateTitle(PatientDTO dto) {
        if (dto.getTitle() == null || dto.getTitle().trim().isEmpty()) {
            dto.setTitle(null);
            return;
        }
        String title = dto.getTitle().trim();
        if (!ALLOWED_PATIENT_TITLES.contains(title)) {
            throw new IllegalArgumentException("Invalid patient title. Allowed values: Mr., Mrs., Ms., M/S, Kumari, Baby of");
        }
        dto.setTitle(title);
    }

    private PatientEntity mapPatientDTOToEntity(PatientDTO dto, String currentUser) {
        PatientEntity entity = new PatientEntity();
        updatePatientEntityFromDTO(entity, dto, currentUser);
        entity.setGender(dto.getGender());
        return entity;
    }

    private VisitEntity mapVisitDTOToEntity(VisitDTO visitDTO, Lab lab, String currentUser) {
        VisitEntity visit = new VisitEntity();
        
        // Generate unique visit code using sequence generator
        String visitCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.VISIT);
        visit.setVisitCode(visitCode);
        
        Instant currentDateTime = Instant.now();
        visit.setVisitTime(currentDateTime); // Set visit time to current date and time
        if (visitDTO.getVisitDate() != null) {
            visit.setVisitDate(visitDTO.getVisitDate());
        } else {
            LocalDate istDate = currentDateTime.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate();
            visit.setVisitDate(istDate);
        }
        visit.setVisitType(visitDTO.getVisitType());
        visit.setVisitStatus(visitDTO.getVisitStatus());
        visit.setVisitDescription(visitDTO.getVisitDescription());

        //----new fields for cancellation
        visit.setVisitCancellationReason(visitDTO.getVisitCancellationReason());
        visit.setVisitCancellationDate(visitDTO.getVisitCancellationDate());
        visit.setVisitCancellationBy(visitDTO.getVisitCancellationBy());
        visit.setVisitCancellationTime(visitDTO.getVisitCancellationTime());
        visit.setCreatedBy(currentUser);
        if (visitDTO.getDoctorId() != null) {
            Optional<Doctors> doctorOpt = doctorRepository.findById(visitDTO.getDoctorId());
            if (doctorOpt.isPresent()) {
                Doctors doctor = doctorOpt.get();
                if (!lab.getDoctors().contains(doctor)) {
                    throw new RuntimeException("Doctor does not belong to the lab");
                }
                visit.setDoctor(doctor);
            }
        }
        if (visitDTO.getTestIds() != null && !visitDTO.getTestIds().isEmpty()) {
            List<Test> tests = testRepository.findAllById(visitDTO.getTestIds());
            if (tests.stream().anyMatch(test -> !lab.getTests().contains(test))) {
                throw new RuntimeException("Test does not belong to the lab");
            }
            visit.setTests(new HashSet<>(tests));
        }
        if (visitDTO.getPackageIds() != null && !visitDTO.getPackageIds().isEmpty()) {
            List<HealthPackage> healthPackages = healthPackageRepository.findAllById(visitDTO.getPackageIds());
            if (healthPackages.stream().anyMatch(pkg -> !lab.getHealthPackages().contains(pkg))) {
                throw new RuntimeException("Health package does not belong to the lab");
            }
            visit.setPackages(new HashSet<>(healthPackages));
        }
        if (visitDTO.getInsuranceIds() != null && !visitDTO.getInsuranceIds().isEmpty()) {
            List<InsuranceEntity> insurance = insuranceRepository.findAllById(visitDTO.getInsuranceIds());
            if (insurance.stream().anyMatch(ins -> !lab.getInsurance().contains(ins))) {
                throw new RuntimeException("Insurance does not belong to the lab");
            }
            visit.setInsurance(new HashSet<>(insurance));
        }
        visit.getLabs().add(lab);
        // handle billing
        if (visitDTO.getBilling() != null) {
            BillingEntity billing = mapBillingDTOToEntity(visitDTO.getBilling(), lab, currentUser);
            billing.setPackageAmt(visit.getPackages().stream()
                    .map(p -> BigDecimal.valueOf(p.getPrice()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            billing.setPackageDiscount(visit.getPackages().stream()
                    .map(p -> BigDecimal.valueOf(p.getDiscount()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            billing = billingRepository.save(billing); // 💥 Save billing before using it in discounts
            visit.setBilling(billing);
            if (visitDTO.getListOfEachTestDiscount() != null && !visitDTO.getListOfEachTestDiscount().isEmpty()) {
                BillingEntity finalBilling = billing;
                Set<TestDiscountEntity> discountEntities = visitDTO.getListOfEachTestDiscount().stream()
                        .map(discountDTO -> {
                            TestDiscountEntity discountEntity = new TestDiscountEntity();
                            
                            // Generate unique test discount code
                            String testDiscountCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.TEST_DISCOUNT);
                            discountEntity.setTestDiscountCode(testDiscountCode);
                            
                            discountEntity.setTestId(discountDTO.getTestId());
                            discountEntity.setDiscountAmount(discountDTO.getDiscountAmount());
                            discountEntity.setDiscountPercent(discountDTO.getDiscountPercent());
                            discountEntity.setFinalPrice(discountDTO.getFinalPrice());
                            discountEntity.setCreatedBy(currentUser);
                            discountEntity.setUpdatedBy(currentUser);
                            discountEntity.setBilling(finalBilling); // now managed
                            return discountEntity;
                        })
                        .collect(Collectors.toSet());
                testDiscountRepository.saveAll(discountEntities);
            }
        }
        // handle visit TestResults
        if (visitDTO.getTestResult() != null && !visitDTO.getTestResult().isEmpty()) {
            Set<VisitTestResult> testResults = visitDTO.getTestResult().stream()
                    .map(testResultDTO -> {
                        VisitTestResult testResult = new VisitTestResult();
                        // Set visit reference
                        testResult.setVisit(visit);
                        // Set isFilled only if provided in DTO, else stays false
                        if (testResultDTO.getIsFilled() != null) {
                            testResult.setIsFilled(testResultDTO.getIsFilled());
                            testResult.setReportStatus(testResultDTO.getReportStatus() != null
                                    ? testResultDTO.getReportStatus()
                                    : "PENDING");
                        }
                        // Fetch and set test entity
                        testResult.setTest(
                                testResultDTO.getTestId() != null
                                        ? testRepository.findById(testResultDTO.getTestId())
                                        .orElseThrow(() -> new EntityNotFoundException(
                                                "Test not found with ID: " + testResultDTO.getTestId()))
                                        : null
                        );
                        // Set audit fields
                        testResult.setCreatedBy(currentUser);
                        testResult.setUpdatedBy(currentUser);
                        testResult.setTestStatus("ACTIVE");
                        
                        // Generate unique visit test result code
                        String visitTestResultCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.VISIT_TEST_RESULT);
                        testResult.setVisitTestResultCode(visitTestResultCode);

                        return testResult;
                    })
                    .collect(Collectors.toSet());
            visit.setTestResults(testResults);
        }
        return visit;
    }

    public List<PatientList> getPatientbytheirPhoneAndLabId(String phone, Long labId) {
        List<PatientEntity> patients = patientRepository.findByPhoneStartingWithAndLabId(phone, labId);
        return patients.stream()
                .map(patient -> {
                    PatientList patientList = new PatientList();
                    patientList.setId(patient.getPatientId());
                    patientList.setFirstName(patient.getFirstName());
                    patientList.setLastName(patient.getLastName());
                    patientList.setPhone(patient.getPhone());
                    patientList.setCity(patient.getCity());
                    patientList.setGender(patient.getGender());
                    patientList.setDateOfBirth(patient.getDateOfBirth());
                    patientList.setAge(patient.getAge());
                    // Optional: Debug log
                    System.out.println("Mapped PatientList: " + patientList);
                    return patientList;
                })
                .collect(Collectors.toList());
    }

    public void cancelVisit(Long visitId, Long labId, String username, CancellationDataDTO cancellationData) {
        Optional<Lab> labOpt = labRepository.findById(labId);
        if (labOpt.isEmpty()) {
            throw new RuntimeException("Lab not found");
        }
        Lab lab = labOpt.get();
        Optional<VisitEntity> visitOpt = visitRepository.findById(visitId);
        if (visitOpt.isEmpty()) {
            throw new RuntimeException("Visit not found");
        }
        VisitEntity visit = visitOpt.get();
        if (!visit.getLabs().contains(lab)) {
            throw new RuntimeException("Visit does not belong to the specified lab");
        }

        // Update visit cancellation details
        visit.setVisitCancellationReason(cancellationData.getVisitCancellationReason());
        visit.setVisitCancellationDate(LocalDate.parse(cancellationData.getVisitCancellationDate()));
        Instant cancellationTime = LocalDateTime.of(LocalDate.parse(cancellationData.getVisitCancellationDate()), LocalTime.parse(cancellationData.getVisitCancellationTime()))
                .atZone(ZoneId.of("Asia/Kolkata"))
                .toInstant();
        visit.setVisitCancellationTime(cancellationTime);

        visit.setVisitStatus("CANCELLED");
        visit.setUpdatedBy(username);
        visit.setVisitCancellationBy(username);
        
        // Save the visit entity
        visitRepository.save(visit);
    }

    private BillingEntity mapBillingDTOToEntity(BillingDTO billingDTO, Lab lab, String currentUser) {
        BillingEntity billing = billingDTO.getBillingId() != null ?
                billingRepository.findById(billingDTO.getBillingId()).orElse(new BillingEntity()) :
                new BillingEntity();
        
        // Generate unique billing code if it's a new billing
        if (billingDTO.getBillingId() == null || billing.getBillingCode() == null) {
            String billingCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.BILLING);
            billing.setBillingCode(billingCode);
        }

        // Map basic billing fields with null checks and defaults
        billing.setTotalAmount(billingDTO.getTotalAmount() != null ? billingDTO.getTotalAmount() : BigDecimal.ZERO);
        billing.setPaymentStatus(billingDTO.getPaymentStatus() != null ? billingDTO.getPaymentStatus() : "PAID");
        billing.setPaymentMethod(billingDTO.getPaymentMethod() != null ? billingDTO.getPaymentMethod() : "CASH");
        billing.setPaymentDate(billingDTO.getPaymentDate() != null ? billingDTO.getPaymentDate() : LocalDate.now().toString());
        billing.setDiscount(billingDTO.getDiscount() != null ? billingDTO.getDiscount() : BigDecimal.ZERO);
        billing.setGstRate(billingDTO.getGstRate() != null ? billingDTO.getGstRate() : BigDecimal.ZERO);
        billing.setGstAmount(billingDTO.getGstAmount() != null ? billingDTO.getGstAmount() : BigDecimal.ZERO);
        billing.setCgstAmount(billingDTO.getCgstAmount() != null ? billingDTO.getCgstAmount() : BigDecimal.ZERO);
        billing.setSgstAmount(billingDTO.getSgstAmount() != null ? billingDTO.getSgstAmount() : BigDecimal.ZERO);
        billing.setIgstAmount(billingDTO.getIgstAmount() != null ? billingDTO.getIgstAmount() : BigDecimal.ZERO);
        billing.setNetAmount(billingDTO.getNetAmount() != null ? billingDTO.getNetAmount() : BigDecimal.ZERO);
        billing.setDiscountReason(billingDTO.getDiscountReason());
        billing.setPackageAmt(billingDTO.getPackageAmt());
        billing.setPackageDiscount(billingDTO.getPackageDiscount());
        billing.setReceivedAmount(billingDTO.getReceivedAmount() != null ? billingDTO.getReceivedAmount() : BigDecimal.ZERO);

        //set the actual received amount - this should be the net amount received (after refunds)
        BigDecimal actualReceived = (billingDTO.getReceivedAmount() != null ? billingDTO.getReceivedAmount() : BigDecimal.ZERO)
                .subtract(billingDTO.getRefundAmount() != null ? billingDTO.getRefundAmount() : BigDecimal.ZERO);
        billing.setActualReceivedAmount(actualReceived.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : actualReceived);

        // Calculate due amount based on actual received amount: netAmount - actualReceivedAmount
        BigDecimal netAmount = billingDTO.getNetAmount() != null ? billingDTO.getNetAmount() : BigDecimal.ZERO;
        BigDecimal actualReceivedAmount = billing.getActualReceivedAmount();
        BigDecimal dueAmount = netAmount.subtract(actualReceivedAmount);
        billing.setDueAmount(dueAmount.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : dueAmount);
//        billing.setRefundAmount(billingDTO.getRefundAmount() != null ? billingDTO.getRefundAmount() : BigDecimal.ZERO)






        // Audit fields
        billing.setBillingTime(LocalTime.now(ZoneId.of("Asia/Kolkata")));
        billing.setBillingDate(LocalDate.now().toString());
        billing.setCreatedBy(currentUser);
        billing.setUpdatedBy(currentUser);

        // Keep existing transactions - do not clear them

        // Handle transactions - only create if there's actual money movement
//        if (billingDTO.getTransactions() != null && !billingDTO.getTransactions().isEmpty()) {
//            for (TransactionDTO transactionDTO : billingDTO.getTransactions()) {
//                // Only create transaction if there's actual money movement
//                BigDecimal receivedAmount = transactionDTO.getReceivedAmount() != null ? transactionDTO.getReceivedAmount() : BigDecimal.ZERO;
//                BigDecimal refundAmount = transactionDTO.getRefundAmount() != null ? transactionDTO.getRefundAmount() : BigDecimal.ZERO;
//
//                if (receivedAmount.compareTo(BigDecimal.ZERO) > 0 || refundAmount.compareTo(BigDecimal.ZERO) > 0) {
//                    TransactionEntity transaction = new TransactionEntity();
//
//                    transaction.setPaymentMethod(transactionDTO.getPaymentMethod() != null ? transactionDTO.getPaymentMethod() : "CASH");
//                    transaction.setUpiId(transactionDTO.getUpiId());
//                    transaction.setUpiAmount(transactionDTO.getUpiAmount() != null ? transactionDTO.getUpiAmount() : BigDecimal.ZERO);
//                    transaction.setCardAmount(transactionDTO.getCardAmount() != null ? transactionDTO.getCardAmount() : BigDecimal.ZERO);
//                    transaction.setCashAmount(transactionDTO.getCashAmount() != null ? transactionDTO.getCashAmount() : BigDecimal.ZERO);
//                    transaction.setReceivedAmount(transactionDTO.getReceivedAmount() != null ? transactionDTO.getReceivedAmount() : BigDecimal.ZERO);
//                    transaction.setRefundAmount(transactionDTO.getRefundAmount() != null ? transactionDTO.getRefundAmount() : BigDecimal.ZERO);
//                    transaction.setDueAmount(transactionDTO.getDueAmount() != null ? transactionDTO.getDueAmount() : BigDecimal.ZERO);
//                    transaction.setPaymentDate(transactionDTO.getPaymentDate() != null ? transactionDTO.getPaymentDate() : LocalDate.now().toString());
//                    transaction.setRemarks(transactionDTO.getRemarks());
//                    transaction.setCreatedBy(currentUser);
//
//                    // Set bidirectional relationship
//                    transaction.setBilling(billing);
//                    billing.getTransactions().add(transaction);
//                }
//            }
//        }
        // Add lab association (avoid duplicates)

        // Handle transactions - only create if there's actual money movement
        // Handle transactions - only create if there's actual money movement
        if (billingDTO.getTransactions() != null && !billingDTO.getTransactions().isEmpty()) {
            for (TransactionDTO transactionDTO : billingDTO.getTransactions()) {
                BigDecimal receivedAmount = transactionDTO.getReceivedAmount() != null ? transactionDTO.getReceivedAmount() : BigDecimal.ZERO;
                BigDecimal refundAmount   = transactionDTO.getRefundAmount()   != null ? transactionDTO.getRefundAmount()   : BigDecimal.ZERO;

                // ✅ Payment transaction row
                if (receivedAmount.compareTo(BigDecimal.ZERO) > 0) {
                    TransactionEntity paymentTransaction = new TransactionEntity();
                    
                    // Generate unique transaction code
                    String transactionCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.TRANSACTION);
                    paymentTransaction.setTransactionCode(transactionCode);
                    
                    paymentTransaction.setPaymentMethod(transactionDTO.getPaymentMethod() != null ? transactionDTO.getPaymentMethod() : "CASH");
                    paymentTransaction.setUpiId(transactionDTO.getUpiId() != null ? transactionDTO.getUpiId() : "");
                    paymentTransaction.setUpiAmount(transactionDTO.getUpiAmount() != null ? transactionDTO.getUpiAmount() : BigDecimal.ZERO);
                    paymentTransaction.setCardAmount(transactionDTO.getCardAmount() != null ? transactionDTO.getCardAmount() : BigDecimal.ZERO);
                    paymentTransaction.setCashAmount(transactionDTO.getCashAmount() != null ? transactionDTO.getCashAmount() : BigDecimal.ZERO);
                    paymentTransaction.setReceivedAmount(receivedAmount);
                    paymentTransaction.setRefundAmount(BigDecimal.ZERO); // no refund in this row
                    paymentTransaction.setDueAmount(transactionDTO.getDueAmount() != null ? transactionDTO.getDueAmount() : BigDecimal.ZERO);
                    paymentTransaction.setPaymentDate(transactionDTO.getPaymentDate() != null ? transactionDTO.getPaymentDate() : LocalDate.now().toString());
                    paymentTransaction.setRemarks(transactionDTO.getRemarks() != null ? transactionDTO.getRemarks() : "");
                    paymentTransaction.setCreatedBy(currentUser != null ? currentUser : "");
                    paymentTransaction.setBilling(billing);

                    billing.getTransactions().add(paymentTransaction);
                }

                // ✅ Refund transaction row (Overpayment refund)
                if (refundAmount.compareTo(BigDecimal.ZERO) > 0) {
                    TransactionEntity refundTransaction = new TransactionEntity();
                    
                    // Generate unique transaction code for refund
                    String refundTransactionCode = sequenceGeneratorService.generateCode(lab.getId(), EntityType.TRANSACTION);
                    refundTransaction.setTransactionCode(refundTransactionCode);
                    
                    refundTransaction.setPaymentMethod("REFUND"); // always REFUND for overpayment
                    refundTransaction.setUpiId(""); // blank
                    refundTransaction.setUpiAmount(BigDecimal.ZERO);
                    refundTransaction.setCardAmount(BigDecimal.ZERO);
                    refundTransaction.setCashAmount(BigDecimal.ZERO);
                    refundTransaction.setReceivedAmount(BigDecimal.ZERO);
                    refundTransaction.setRefundAmount(refundAmount);
                    refundTransaction.setDueAmount(transactionDTO.getDueAmount() != null ? transactionDTO.getDueAmount() : BigDecimal.ZERO);
                    refundTransaction.setPaymentDate(transactionDTO.getPaymentDate() != null ? transactionDTO.getPaymentDate() : LocalDate.now().toString());
                    refundTransaction.setRemarks("Refund for overpayment"); // fixed remark
                    refundTransaction.setCreatedBy(currentUser != null ? currentUser : "");
                    refundTransaction.setBilling(billing);

                    billing.getTransactions().add(refundTransaction);
                }
            }
        }



        billing.getLabs().add(lab);

        return billing;
    }


    public Optional<BillingEntity> getBillingById(Long billingId) {
        return billingRepository.findById(billingId);
    }

    public BillDTO addPartialPayment(BillingEntity billing, BillDtoDue billDTO, String username) {
        if (billing == null || billDTO == null) {
            throw new IllegalArgumentException("Billing and billDTO cannot be null");
        }
        TransactionDTO transactionDTO = billDTO.getTransaction();
        if (transactionDTO == null) {
            throw new IllegalArgumentException("Transaction data is required");
        }

        // Validate received amount
        if (transactionDTO.getReceivedAmount() == null ||
                transactionDTO.getReceivedAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Received amount must be positive");
        }

        // Use BillingManagementService for proper calculation and consistency
        BillingEntity updatedBilling = billingManagementService.addPayment(
                billing.getId(),
                transactionDTO.getReceivedAmount(),
                transactionDTO.getPaymentMethod() != null ? transactionDTO.getPaymentMethod() : "CASH",
                transactionDTO.getUpiId(),
                transactionDTO.getUpiAmount(),
                transactionDTO.getCardAmount(),
                transactionDTO.getCashAmount(),
                username
        );

        // Update additional billing fields if provided in DTO
        boolean needsUpdate = false;
        if (billDTO.getPaymentMethod() != null && !billDTO.getPaymentMethod().equals(updatedBilling.getPaymentMethod())) {
            updatedBilling.setPaymentMethod(billDTO.getPaymentMethod());
            needsUpdate = true;
        }
        if (billDTO.getPaymentDate() != null && !billDTO.getPaymentDate().equals(updatedBilling.getPaymentDate())) {
            updatedBilling.setPaymentDate(billDTO.getPaymentDate());
            needsUpdate = true;
        }

        // Save if any additional updates were made
        if (needsUpdate) {
            updatedBilling = billingRepository.save(updatedBilling);
        }

        return new BillDTO(updatedBilling);
    }

}


