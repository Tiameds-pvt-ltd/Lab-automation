package tiameds.com.tiameds.services.lab;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.dto.auth.MemberRegisterDto;
import tiameds.com.tiameds.dto.lab.AreaManagerDTO;
import tiameds.com.tiameds.dto.lab.AreaManagerRequest;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.LabApprovalStatus;
import tiameds.com.tiameds.entity.Role;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.AreaManagerRepository;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.services.auth.MemberUserServices;
import tiameds.com.tiameds.utils.LabAccessableFilter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Area managers: users with the ADMIN role (so every existing admin permission applies unchanged) plus the
 * AREA_MANAGER role, who are members of one or more labs.
 *
 * Every self-onboarded customer is a SUPERADMIN, so the role alone is not enough to act on a lab or a user:
 * each operation is limited to the labs the calling super admin created.
 */
@Service
public class AreaManagerService {

    public static final String ROLE_AREA_MANAGER = "AREA_MANAGER";
    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_SUPERADMIN = "SUPERADMIN";

    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9. ()-]{7,25}$");

    private final UserRepository userRepository;
    private final LabRepository labRepository;
    private final AreaManagerRepository areaManagerRepository;
    private final MemberUserServices memberUserServices;
    private final LabAccessableFilter labAccessableFilter;

    public AreaManagerService(UserRepository userRepository,
                              LabRepository labRepository,
                              AreaManagerRepository areaManagerRepository,
                              MemberUserServices memberUserServices,
                              LabAccessableFilter labAccessableFilter) {
        this.userRepository = userRepository;
        this.labRepository = labRepository;
        this.areaManagerRepository = areaManagerRepository;
        this.memberUserServices = memberUserServices;
        this.labAccessableFilter = labAccessableFilter;
    }

    /** The result of a change, with the state before it for the audit trail ({@code before} is null on create). */
    public record Change(AreaManagerDTO before, AreaManagerDTO after) {
    }

    @Transactional
    public Change create(Long ownerId, AreaManagerRequest request) {
        User owner = requireSuperAdmin(ownerId);

        String username = required(request.username(), "Username is mandatory");
        // OTP verification looks the user up by the lower-cased email, so it has to be stored that way
        String email = required(request.email(), "Email is mandatory").toLowerCase(Locale.ROOT);
        String phone = required(request.phone(), "Phone number is mandatory");
        if (request.password() == null || request.password().length() < MIN_PASSWORD_LENGTH) {
            throw error(HttpStatus.BAD_REQUEST, "Password must be at least 8 characters long");
        }
        if (!EMAIL.matcher(email).matches()) {
            throw error(HttpStatus.BAD_REQUEST, "Email should be valid");
        }
        if (!PHONE.matcher(phone).matches()) {
            throw error(HttpStatus.BAD_REQUEST, "Phone number is invalid");
        }

        MemberRegisterDto member = new MemberRegisterDto();
        member.setUsername(username);
        member.setPassword(request.password());
        member.setEmail(email);
        member.setFirstName(required(request.firstName(), "First name is mandatory"));
        member.setLastName(required(request.lastName(), "Last name is mandatory"));
        member.setPhone(phone);
        member.setCity(required(request.city(), "City is mandatory"));
        member.setAddress(optional(request.address()));
        member.setState(optional(request.state()));
        member.setZip(optional(request.zip()));
        member.setCountry(optional(request.country()));
        member.setVerified(true);
        member.setEnabled(true);
        member.setRoles(List.of(ROLE_ADMIN, ROLE_AREA_MANAGER));

        if (userRepository.existsByUsername(username)) {
            throw error(HttpStatus.CONFLICT, "Username already exists");
        }
        if (userRepository.existsByEmail(email)) {
            throw error(HttpStatus.CONFLICT, "Email already exists");
        }

        List<Lab> labs = new ArrayList<>();
        for (Long labId : sortedLabIds(request.labIds())) {
            Lab lab = requireOwnedLab(labId, ownerId);
            requireAssignable(lab);
            labs.add(lab);
        }

        User user;
        try {
            memberUserServices.createUserAndAddToLab(member, labs.get(0), owner);
            user = userRepository.findByUsername(username)
                    .orElseThrow(() -> new IllegalStateException("Area manager was not saved"));
        } catch (RuntimeException e) {
            // two requests with the same username or email can both pass the checks above
            if (e instanceof DataIntegrityViolationException || e.getCause() instanceof DataIntegrityViolationException) {
                throw error(HttpStatus.CONFLICT, "Username or email already exists");
            }
            throw e;
        }
        for (Lab lab : labs.subList(1, labs.size())) {
            lab.getMembers().add(user);
        }

        return new Change(null, AreaManagerDTO.of(user, labs));
    }

    @Transactional(readOnly = true)
    public List<AreaManagerDTO> list(Long ownerId) {
        requireSuperAdmin(ownerId);
        return areaManagerRepository.findVisibleToOwner(ROLE_AREA_MANAGER, ownerId).stream()
                .filter(user -> !roleNames(user).contains(ROLE_SUPERADMIN))
                .map(user -> AreaManagerDTO.of(user, ownedLabs(user.getId(), ownerId)))
                .toList();
    }

    @Transactional(readOnly = true)
    public AreaManagerDTO get(Long ownerId, Long userId) {
        requireSuperAdmin(ownerId);
        User user = requireAreaManager(userId, ownerId);
        return AreaManagerDTO.of(user, ownedLabs(userId, ownerId));
    }

    /** Replaces the caller's labs assigned to this area manager. Labs of other owners are never touched. */
    @Transactional
    public Change replaceLabs(Long ownerId, Long userId, Set<Long> labIds) {
        requireSuperAdmin(ownerId);
        User user = requireAreaManager(userId, ownerId);
        Set<Long> requestedIds = sortedLabIds(labIds);

        List<Lab> current = ownedLabs(userId, ownerId);
        AreaManagerDTO before = AreaManagerDTO.of(user, current);
        Set<Long> currentIds = current.stream().map(Lab::getId).collect(Collectors.toSet());

        // validate the whole request before changing anything
        List<Lab> requested = new ArrayList<>();
        List<Lab> added = new ArrayList<>();
        for (Long labId : requestedIds) {
            Lab lab = requireOwnedLab(labId, ownerId);
            if (!currentIds.contains(labId)) {
                requireAssignable(lab);
                added.add(lab);
            }
            requested.add(lab);
        }

        for (Lab lab : current) {
            if (!requestedIds.contains(lab.getId())) {
                lab.getMembers().removeIf(member -> member.getId().equals(userId));
            }
        }
        added.forEach(lab -> lab.getMembers().add(user));

        return new Change(before, AreaManagerDTO.of(user, requested));
    }

    /** Disabling also ends every session the area manager has open. */
    @Transactional
    public Change setEnabled(Long ownerId, Long userId, Boolean enabled) {
        requireSuperAdmin(ownerId);
        if (enabled == null) {
            throw error(HttpStatus.BAD_REQUEST, "enabled field is required");
        }
        User user = requireAreaManager(userId, ownerId);

        // enabled is account wide, so it may not reach into another owner's labs
        boolean hasForeignLab = labRepository.findLabsByUserId(userId).stream()
                .anyMatch(lab -> !isOwnedBy(lab, ownerId));
        if (hasForeignLab) {
            throw error(HttpStatus.FORBIDDEN,
                    "This area manager also has labs that are not yours; remove your labs from them instead");
        }

        List<Lab> labs = ownedLabs(userId, ownerId);
        AreaManagerDTO before = AreaManagerDTO.of(user, labs);
        if (user.isEnabled() != enabled) {
            user.setEnabled(enabled);
            if (!enabled) {
                user.setTokenVersion(user.getTokenVersion() + 1);
            }
            userRepository.save(user);
        }
        return new Change(before, AreaManagerDTO.of(user, labs));
    }

    private User requireSuperAdmin(Long ownerId) {
        return userRepository.findById(ownerId)
                .filter(user -> roleNames(user).contains(ROLE_SUPERADMIN))
                .orElseThrow(() -> error(HttpStatus.FORBIDDEN, "Only a SUPERADMIN can manage area managers"));
    }

    /** Answers "not found" for anyone the caller may not manage, so user ids cannot be probed. */
    private User requireAreaManager(Long userId, Long ownerId) {
        return userRepository.findById(userId)
                .filter(user -> {
                    Set<String> roles = roleNames(user);
                    return roles.contains(ROLE_AREA_MANAGER) && !roles.contains(ROLE_SUPERADMIN);
                })
                .filter(user -> (user.getCreatedBy() != null && ownerId.equals(user.getCreatedBy().getId()))
                        || !ownedLabs(userId, ownerId).isEmpty())
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Area manager not found"));
    }

    private Lab requireOwnedLab(Long labId, Long ownerId) {
        return labRepository.findById(labId)
                .filter(lab -> isOwnedBy(lab, ownerId))
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Lab " + labId + " not found"));
    }

    private void requireAssignable(Lab lab) {
        if (!labAccessableFilter.isLabAccessible(lab) || lab.getApprovalStatus() != LabApprovalStatus.APPROVED) {
            throw error(HttpStatus.BAD_REQUEST, "Lab " + lab.getId() + " is not active and approved");
        }
    }

    private List<Lab> ownedLabs(Long userId, Long ownerId) {
        return labRepository.findLabsByUserId(userId).stream()
                .filter(lab -> isOwnedBy(lab, ownerId))
                .sorted(Comparator.comparingLong(Lab::getId))
                .toList();
    }

    private static boolean isOwnedBy(Lab lab, Long ownerId) {
        return lab.getCreatedBy() != null && ownerId.equals(lab.getCreatedBy().getId());
    }

    private static Set<Long> sortedLabIds(Set<Long> labIds) {
        if (labIds == null || labIds.isEmpty() || labIds.stream().anyMatch(id -> id == null)) {
            throw error(HttpStatus.BAD_REQUEST, "Assign at least one lab");
        }
        return new TreeSet<>(labIds);
    }

    private static Set<String> roleNames(User user) {
        return user.getRoles().stream().map(Role::getName).collect(Collectors.toSet());
    }

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) {
            throw error(HttpStatus.BAD_REQUEST, message);
        }
        return value.trim();
    }

    // the columns behind these are not nullable for bean validation, so an omitted value is stored empty
    private static String optional(String value) {
        return value == null ? "" : value.trim();
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
