package tiameds.com.tiameds.services.lab;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.dto.lab.PregnancyIdentityDTO;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.PatientEntity;
import tiameds.com.tiameds.entity.PatientPregnancyIdentityEntity;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.PatientPregnancyIdentityRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.utils.AadhaarValidator;
import tiameds.com.tiameds.utils.EncryptionUtil;
import tiameds.com.tiameds.utils.LabAccessableFilter;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PatientPregnancyIdentityServiceTest {

    private static final long LAB = 1L;
    private static final long PATIENT = 7L;
    // Made-up test number, not a real person's
    private static final String AADHAAR = "234123412346";
    private static final byte[] PDF = "%PDF-1.4 test".getBytes();

    private final PatientPregnancyIdentityRepository repository = mock(PatientPregnancyIdentityRepository.class);
    private final PaymentDocumentStorage storage = mock(PaymentDocumentStorage.class);
    private final EncryptionUtil encryption = mock(EncryptionUtil.class);
    private final UserRepository users = mock(UserRepository.class);
    private final User user = new User();
    private final PatientEntity patient = new PatientEntity();
    private PatientPregnancyIdentityService service;

    @BeforeEach
    void setUp() {
        LabRepository labs = mock(LabRepository.class);
        LabAccessableFilter filter = mock(LabAccessableFilter.class);
        Lab lab = new Lab();
        when(labs.findById(LAB)).thenReturn(Optional.of(lab));
        when(filter.isLabAccessible(lab)).thenReturn(true);

        user.setId(3L);
        user.setUsername("desk");
        when(users.existsByIdAndLabsId(3L, LAB)).thenReturn(true);

        patient.setGender("female");
        when(repository.findPatientOfLab(PATIENT, LAB)).thenReturn(Optional.of(patient));
        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(encryption.encrypt(anyString())).thenReturn("cipher");

        service = new PatientPregnancyIdentityService(repository, labs, users, filter, storage, encryption,
                mock(PlatformTransactionManager.class), 1024);
    }

    @Test
    void validatorRequiresTwelveDigitsOnly() {
        assertTrue(AadhaarValidator.isValid(AADHAAR));
        assertTrue(AadhaarValidator.isValid(AadhaarValidator.normalize("2341 2341-2346")));
        assertTrue(AadhaarValidator.isValid("234123412345"));
        assertFalse(AadhaarValidator.isValid("23412341234"));
        assertFalse(AadhaarValidator.isValid("2341234123456"));
        assertFalse(AadhaarValidator.isValid("23412341234A"));
        assertFalse(AadhaarValidator.isValid(null));
    }

    @Test
    void addStoresEncryptedNumberAndReturnsItMasked() {
        PregnancyIdentityDTO result = service.save(user, LAB, PATIENT, "2341 2341 2346");

        assertEquals("XXXX XXXX 2346", result.maskedAadhaar());
        verify(encryption).encrypt(AADHAAR);
        verify(repository).saveAndFlush(argThat(e -> "cipher".equals(e.getAadhaarEncrypted())
                && "desk".equals(e.getCreatedBy())));
    }

    @Test
    void addNeedsNumber() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> service.save(user, LAB, PATIENT, " "));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void invalidNumberAndMalePatientAreRejected() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> service.save(user, LAB, PATIENT, "23412341234"));
        patient.setGender("male");
        assertStatus(HttpStatus.BAD_REQUEST, () -> service.save(user, LAB, PATIENT, AADHAAR));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void editWithBlankNumberKeepsTheStoredOne() {
        existing(null);

        assertEquals("XXXX XXXX 9999", service.save(user, LAB, PATIENT, "").maskedAadhaar());
        verify(encryption, never()).encrypt(anyString());
    }

    @Test
    void outsidersAndOtherLabsPatientsAreRefused() {
        assertStatus(HttpStatus.NOT_FOUND, () -> service.get(user, LAB, 999L));
        when(users.existsByIdAndLabsId(3L, LAB)).thenReturn(false);
        assertStatus(HttpStatus.FORBIDDEN, () -> service.get(user, LAB, PATIENT));
    }

    @Test
    void replacingTheDocumentRemovesTheOldFile() {
        existing("old-key");

        service.uploadDocument(user, LAB, PATIENT, new MockMultipartFile("file", "a.pdf", "text/plain", PDF));

        verify(storage).upload(startsWith("labs/1/patients/7/identity/"), eq(PDF), eq("application/pdf"));
        verify(storage).discard("old-key");
    }

    @Test
    void failedSaveRemovesTheNewFileAndKeepsTheOld() {
        existing("old-key");
        when(repository.saveAndFlush(any())).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, () -> service.uploadDocument(user, LAB, PATIENT,
                new MockMultipartFile("file", "a.pdf", "application/pdf", PDF)));

        verify(storage).discard(startsWith("labs/1/patients/7/identity/"));
        verify(storage, never()).discard("old-key");
    }

    @Test
    void documentTypeAndSizeAreChecked() {
        existing(null);

        assertStatus(HttpStatus.BAD_REQUEST, () -> service.uploadDocument(user, LAB, PATIENT,
                new MockMultipartFile("file", "a.pdf", "application/pdf", "not a pdf".getBytes())));
        assertStatus(HttpStatus.PAYLOAD_TOO_LARGE, () -> service.uploadDocument(user, LAB, PATIENT,
                new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[2048])));
        verify(storage, never()).upload(any(), any(), any());
    }

    @Test
    void deleteRemovesRowAndFile() {
        PatientPregnancyIdentityEntity identity = existing("old-key");

        service.delete(user, LAB, PATIENT);

        verify(repository).delete(identity);
        verify(storage).discard("old-key");
    }

    private PatientPregnancyIdentityEntity existing(String documentKey) {
        PatientPregnancyIdentityEntity identity = new PatientPregnancyIdentityEntity();
        identity.setPatientId(PATIENT);
        identity.setAadhaarLast4("9999");
        identity.setDocumentS3Key(documentKey);
        when(repository.findByLabIdAndPatientId(LAB, PATIENT)).thenReturn(Optional.of(identity));
        return identity;
    }

    private static void assertStatus(HttpStatus expected, Runnable action) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(expected, e.getStatusCode());
    }
}
