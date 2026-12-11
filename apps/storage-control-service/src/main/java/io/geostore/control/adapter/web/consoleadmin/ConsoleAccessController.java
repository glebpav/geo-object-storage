package io.geostore.control.adapter.web.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleAccess;
import io.geostore.control.application.usecase.consoleadmin.GetConsoleAccessUseCase;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
class ConsoleAccessController {
    private final GetConsoleAccessUseCase getConsoleAccessUseCase;

    ConsoleAccessController(GetConsoleAccessUseCase getConsoleAccessUseCase) {
        this.getConsoleAccessUseCase = getConsoleAccessUseCase;
    }

    @GetMapping("/v1/console/access")
    ConsoleAccess.Actions access(
        @AuthenticationPrincipal Jwt jwt,
        @RequestParam(required = false) UUID bucketId
    ) {
        return getConsoleAccessUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            bucketId
        );
    }
}
