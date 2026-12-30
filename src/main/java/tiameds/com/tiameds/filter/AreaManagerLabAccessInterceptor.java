package tiameds.com.tiameds.filter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import tiameds.com.tiameds.entity.Role;
import tiameds.com.tiameds.entity.User;
import tiameds.com.tiameds.repository.UserRepository;
import tiameds.com.tiameds.services.auth.MyUserDetails;
import tiameds.com.tiameds.services.lab.AreaManagerService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Keeps area managers inside the labs assigned to them. Applies to every request that names a lab as a
 * {labId} path variable or a labId request parameter, including endpoints that have no membership check of
 * their own. Only area managers are affected; everyone else passes through untouched.
 */
@Slf4j
@Component
public class AreaManagerLabAccessInterceptor implements HandlerInterceptor {

    private static final String LAB_ID = "labId";

    private final UserRepository userRepository;

    public AreaManagerLabAccessInterceptor(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof MyUserDetails details)) {
            return true;
        }
        User user = details.getUser();
        var roles = user.getRoles().stream().map(Role::getName).collect(Collectors.toSet());
        if (!roles.contains(AreaManagerService.ROLE_AREA_MANAGER)
                || roles.contains(AreaManagerService.ROLE_SUPERADMIN)) {
            return true;
        }

        for (String requested : requestedLabIds(request)) {
            Long labId = parse(requested);
            // a value that is not a number never reaches lab data: Spring rejects it with 400
            if (labId != null && !userRepository.existsByIdAndLabsId(user.getId(), labId)) {
                log.warn("Area manager {} was refused access to lab {}", user.getId(), labId);
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                response.getWriter().write(
                        "{\"status\":\"error\",\"message\":\"You do not have access to this lab\"}");
                return false;
            }
        }
        return true;
    }

    private List<String> requestedLabIds(HttpServletRequest request) {
        List<String> labIds = new ArrayList<>();
        Object pathVariables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (pathVariables instanceof Map<?, ?> variables && variables.get(LAB_ID) != null) {
            labIds.add(variables.get(LAB_ID).toString());
        }
        String[] parameters = request.getParameterValues(LAB_ID);
        if (parameters != null) {
            for (String parameter : parameters) {
                // Spring also binds "1,2" to a list, so check every part
                labIds.addAll(List.of(parameter.split(",")));
            }
        }
        return labIds;
    }

    private Long parse(String value) {
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
