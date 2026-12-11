package de.pitpath.sitevisit.constants;

import java.net.URI;
import lombok.experimental.UtilityClass;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@UtilityClass
public class AppUrls {
    public static final String CHECKLISTS = AppConstants.API_PREFIX + "/checklists";
    public static final String VISITS = AppConstants.API_PREFIX + "/visits";
    public static final String EVAL = AppConstants.API_PREFIX + "/eval";

    public static URI location(String pathSegment, Object id) {
        return ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(id)
                .toUri();
    }
}
