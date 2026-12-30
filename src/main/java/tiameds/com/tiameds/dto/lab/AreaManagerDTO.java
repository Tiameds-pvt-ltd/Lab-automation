package tiameds.com.tiameds.dto.lab;

import tiameds.com.tiameds.entity.Lab;
import tiameds.com.tiameds.entity.Role;
import tiameds.com.tiameds.entity.User;

import java.util.List;

/**
 * @param labs only the labs that belong to the super admin who is asking
 */
public record AreaManagerDTO(
        Long id,
        String username,
        String email,
        String firstName,
        String lastName,
        String phone,
        String city,
        boolean enabled,
        List<String> roles,
        List<AssignedLab> labs
) {

    public record AssignedLab(Long labId, String name, String city, Boolean isActive) {
    }

    public static AreaManagerDTO of(User user, List<Lab> labs) {
        return new AreaManagerDTO(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getFirstName(),
                user.getLastName(),
                user.getPhone(),
                user.getCity(),
                user.isEnabled(),
                user.getRoles().stream().map(Role::getName).sorted().toList(),
                labs.stream()
                        .map(lab -> new AssignedLab(lab.getId(), lab.getName(), lab.getCity(), lab.getIsActive()))
                        .toList());
    }
}
