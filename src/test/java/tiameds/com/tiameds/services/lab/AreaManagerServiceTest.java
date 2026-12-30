package tiameds.com.tiameds.services.lab;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tiameds.com.tiameds.dto.lab.AreaManagerRequest;
import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.Role;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.AreaManagerRepository;
import tiameds.com.tiameds.repository.LabRepository;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.services.auth.MemberUserServices;
import tiameds.com.tiameds.utils.LabAccessableFilter;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AreaManagerServiceTest {

    private static final long OWNER = 1L;
    private static final long OTHER_OWNER = 2L;
    private static final long MANAGER = 10L;

    private UserRepository users;
    private LabRepository labs;
    private MemberUserServices memberUserServices;
    private AreaManagerService service;

    private User owner;
    private User manager;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        labs = mock(LabRepository.class);
        memberUserServices = mock(MemberUserServices.class);
        service = new AreaManagerService(users, labs, mock(AreaManagerRepository.class), memberUserServices,
                new LabAccessableFilter(labs));

        owner = user(OWNER, "SUPERADMIN");
        manager = user(MANAGER, "ADMIN", "AREA_MANAGER");
        manager.setCreatedBy(owner);
    }

    @Test
    void anAdminCannotManageAreaManagers() {
        user(5L, "ADMIN");

        assertStatus(HttpStatus.FORBIDDEN, () -> service.list(5L));
    }

    @Test
    void cannotCreateWithAnotherOwnersLab() {
        lab(100L, OTHER_OWNER, manager);

        assertStatus(HttpStatus.NOT_FOUND, () -> service.create(OWNER, request(Set.of(100L))));
        verifyNoInteractions(memberUserServices);
    }

    @Test
    void cannotCreateWithoutALab() {
        assertStatus(HttpStatus.BAD_REQUEST, () -> service.create(OWNER, request(Set.of())));
        verifyNoInteractions(memberUserServices);
    }

    @Test
    void replacingLabsAddsAndRemovesOnlyTheOwnersLabs() {
        Lab first = lab(100L, OWNER, manager);
        Lab second = lab(101L, OWNER);
        Lab foreign = lab(200L, OTHER_OWNER, manager);
        assigned(first, foreign);

        AreaManagerService.Change change = service.replaceLabs(OWNER, MANAGER, Set.of(101L));

        assertFalse(first.getMembers().contains(manager));
        assertTrue(second.getMembers().contains(manager));
        assertTrue(foreign.getMembers().contains(manager));
        assertEquals(List.of(101L), change.after().labs().stream().map(l -> l.labId()).toList());
    }

    @Test
    void aRefusedRequestChangesNothing() {
        Lab first = lab(100L, OWNER, manager);
        lab(200L, OTHER_OWNER);
        assigned(first);

        assertStatus(HttpStatus.NOT_FOUND, () -> service.replaceLabs(OWNER, MANAGER, Set.of(200L)));
        assertTrue(first.getMembers().contains(manager));
    }

    @Test
    void anOrdinaryAdminIsNotTreatedAsAnAreaManager() {
        user(11L, "ADMIN").setCreatedBy(owner);

        assertStatus(HttpStatus.NOT_FOUND, () -> service.replaceLabs(OWNER, 11L, Set.of(100L)));
    }

    @Test
    void disablingEndsOpenSessions() {
        assigned(lab(100L, OWNER, manager));

        service.setEnabled(OWNER, MANAGER, false);

        assertFalse(manager.isEnabled());
        assertEquals(1, manager.getTokenVersion());
        verify(users).save(manager);
    }

    @Test
    void cannotDisableSomeoneWhoAlsoWorksForAnotherOwner() {
        assigned(lab(100L, OWNER, manager), lab(200L, OTHER_OWNER, manager));

        assertStatus(HttpStatus.FORBIDDEN, () -> service.setEnabled(OWNER, MANAGER, false));
        assertTrue(manager.isEnabled());
    }

    private void assertStatus(HttpStatus status, Runnable call) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, call::run);
        assertEquals(status, e.getStatusCode());
    }

    private User user(long id, String... roleNames) {
        User user = new User();
        user.setId(id);
        user.setUsername("user" + id);
        user.setEnabled(true);
        Set<Role> roles = new HashSet<>();
        for (String name : roleNames) {
            Role role = new Role();
            role.setName(name);
            roles.add(role);
        }
        user.setRoles(roles);
        when(users.findById(id)).thenReturn(Optional.of(user));
        return user;
    }

    private Lab lab(long id, long ownerId, User... members) {
        User createdBy = new User();
        createdBy.setId(ownerId);
        Lab lab = new Lab();
        lab.setId(id);
        lab.setName("Lab " + id);
        lab.setIsActive(true);
        lab.setCreatedBy(createdBy);
        lab.setMembers(new HashSet<>(List.of(members)));
        when(labs.findById(id)).thenReturn(Optional.of(lab));
        return lab;
    }

    private void assigned(Lab... assignedLabs) {
        when(labs.findLabsByUserId(MANAGER)).thenReturn(new HashSet<>(List.of(assignedLabs)));
    }

    private AreaManagerRequest request(Set<Long> labIds) {
        return new AreaManagerRequest("areamanager", "Secret@123", "am@example.com", "Area", "Manager",
                "9999999999", null, "Pune", null, null, null, labIds);
    }
}
