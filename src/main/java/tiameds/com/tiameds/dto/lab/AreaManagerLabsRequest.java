package tiameds.com.tiameds.dto.lab;

import java.util.Set;

/**
 * @param labIds the complete list of labs the area manager should have afterwards (not a delta)
 */
public record AreaManagerLabsRequest(Set<Long> labIds) {
}
