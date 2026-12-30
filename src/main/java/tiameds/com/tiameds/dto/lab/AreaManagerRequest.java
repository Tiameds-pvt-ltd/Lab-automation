package tiameds.com.tiameds.dto.lab;

import java.util.Set;

/**
 * Same fields and rules as creating a lab member (MemberRegisterDto), with a list of labs instead of one lab.
 *
 * @param labIds the labs to assign; at least one
 */
public record AreaManagerRequest(
        String username,
        String password,
        String email,
        String firstName,
        String lastName,
        String phone,
        String address,
        String city,
        String state,
        String zip,
        String country,
        Set<Long> labIds
) {

    // The password must never reach a log line, e.g. through framework debug logging of request bodies
    @Override
    public String toString() {
        return "AreaManagerRequest[username=" + username + ", password=***, labIds=" + labIds + "]";
    }
}
