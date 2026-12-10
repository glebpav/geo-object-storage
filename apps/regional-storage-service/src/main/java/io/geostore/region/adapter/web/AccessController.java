package io.geostore.region.adapter.web;

import io.geostore.region.application.boundary.AccessRules;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/buckets/{bucketId}/access")
class AccessController {
    private final AccessRules accessRules;

    AccessController(AccessRules accessRules) {
        this.accessRules = accessRules;
    }

    @GetMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void check(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID bucketId,
            @RequestParam AccessRules.Action action
    ) {
        accessRules.require(
                bucketId,
                UUID.fromString(jwt.getSubject()),
                action
        );
    }
}
