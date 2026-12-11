package io.geostore.control.adapter.web.identityadmin;

import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.IdentityDirectory;
import io.geostore.control.application.usecase.identityadmin.ChangeApplicationCredentialUseCase;
import io.geostore.control.application.usecase.identityadmin.ChangeRegionalCredentialUseCase;
import io.geostore.control.application.usecase.identityadmin.IssueAccountOrInstanceCredentialUseCase;
import io.geostore.control.application.usecase.identityadmin.ListApplicationsUseCase;
import io.geostore.control.application.usecase.identityadmin.RegisterApplicationUseCase;
import io.geostore.control.application.usecase.identityadmin.RegisterRegionUseCase;
import io.geostore.control.application.usecase.identityadmin.RegisterRegionalInstanceUseCase;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@RestController
@RequestMapping("/v1/admin")
public class IdentityAdministration {
    private final EnrollmentCatalog enrollmentCatalog;
    private final RegisterRegionUseCase registerRegionUseCase;
    private final IdentityDirectory identityDirectory;
    private final IssueAccountOrInstanceCredentialUseCase issueAccountOrInstanceCredentialUseCase;
    private final ChangeRegionalCredentialUseCase changeRegionalCredentialUseCase;
    private final RegisterApplicationUseCase registerApplicationUseCase;
    private final ListApplicationsUseCase listApplicationsUseCase;
    private final ChangeApplicationCredentialUseCase changeApplicationCredentialUseCase;
    private final RegisterRegionalInstanceUseCase registerRegionalInstanceUseCase;

    public IdentityAdministration(
        EnrollmentCatalog enrollmentCatalog,
        RegisterRegionUseCase registerRegionUseCase,
        IdentityDirectory identityDirectory,
        IssueAccountOrInstanceCredentialUseCase issueAccountOrInstanceCredentialUseCase,
        ChangeRegionalCredentialUseCase changeRegionalCredentialUseCase,
        RegisterApplicationUseCase registerApplicationUseCase,
        ListApplicationsUseCase listApplicationsUseCase,
        ChangeApplicationCredentialUseCase changeApplicationCredentialUseCase,
        RegisterRegionalInstanceUseCase registerRegionalInstanceUseCase
    ) {
        this.enrollmentCatalog = enrollmentCatalog;
        this.registerRegionUseCase = registerRegionUseCase;
        this.identityDirectory = identityDirectory;
        this.issueAccountOrInstanceCredentialUseCase = issueAccountOrInstanceCredentialUseCase;
        this.changeRegionalCredentialUseCase = changeRegionalCredentialUseCase;
        this.registerApplicationUseCase = registerApplicationUseCase;
        this.listApplicationsUseCase = listApplicationsUseCase;
        this.changeApplicationCredentialUseCase = changeApplicationCredentialUseCase;
        this.registerRegionalInstanceUseCase = registerRegionalInstanceUseCase;
    }

    public record Page<T>(List<T> items) {}

    public record Register(UUID registrationId, String displayName) {}

    public record Instance(
            UUID registrationId,
            String instanceName,
            URI endpoint,
            EnrollmentCatalog.Capacity capacity,
            List<EnrollmentCatalog.PeerLink> links) {}

    @GetMapping("/accounts")
    public Page<IdentityDirectory.Account> accounts(@AuthenticationPrincipal Jwt jwt) {
        return new Page<>(listApplicationsUseCase.execute(UUID.fromString(jwt.getSubject())));
    }

    @PostMapping("/accounts")
    public ResponseEntity<IdentityDirectory.Issued> register(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody Register request
    ) {
        return secret(
                registerApplicationUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    request.registrationId(),
                    request.displayName()
                ));
    }

    @PostMapping("/accounts/{clientId}/credentials/{credentialId}/replacement")
    public ResponseEntity<IdentityDirectory.Issued> replace(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID clientId,
        @PathVariable UUID credentialId
    ) {
        return secret(
                changeApplicationCredentialUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    clientId,
                    credentialId,
                    true
                ));
    }

    @DeleteMapping("/accounts/{clientId}/credentials/{credentialId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID clientId,
        @PathVariable UUID credentialId
    ) {
        changeApplicationCredentialUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            clientId,
            credentialId,
            false
        );
    }

    public record NewRegion(
            String regionId,
            URI endpoint,
            EnrollmentCatalog.Capacity capacity,
            List<EnrollmentCatalog.PeerLink> links) {}

    @PostMapping("/regions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addRegion(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody NewRegion region
    ) {
        registerRegionUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            new EnrollmentCatalog.Request(
                null,
                region.regionId(),
                region.endpoint(),
                null,
                region.capacity(),
                region.links()
            )
        );
    }

    @GetMapping("/regions")
    public Page<EnrollmentCatalog.Region> regions(@AuthenticationPrincipal Jwt jwt) {
        enrollmentCatalog.requireRegionAdmin(UUID.fromString(jwt.getSubject()));
        return new Page<>(enrollmentCatalog.regions());
    }

    @PostMapping("/regions/{regionId}/instances")
    public ResponseEntity<IdentityDirectory.Issued> enroll(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable String regionId,
        @RequestBody Instance request
    ) {
        return secret(
                registerRegionalInstanceUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    new EnrollmentCatalog.Request(
                        request.registrationId(),
                        regionId,
                        request.endpoint(),
                        request.instanceName(),
                        request.capacity(),
                        request.links()
                    )
                ));
    }

    public record Issue(UUID requestId) {}

    @PostMapping({
        "/accounts/{clientId}/credentials",
        "/regions/{region}/instances/{clientId}/credentials"
    })
    public ResponseEntity<IdentityDirectory.Issued> issue(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable(required = false) String region,
        @PathVariable UUID clientId,
        @RequestBody Issue request
    ) {
        return secret(
                issueAccountOrInstanceCredentialUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    region,
                    clientId,
                    request.requestId()
                ));
    }

    @GetMapping("/regions/{region}/instances/{clientId}/credentials")
    public Page<IdentityDirectory.Credential> credentials(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable String region,
        @PathVariable UUID clientId
    ) {
        enrollmentCatalog.requireRegionAdmin(UUID.fromString(jwt.getSubject()));
        if (!enrollmentCatalog.hasInstance(
            region,
            clientId
        )) throw new NoSuchElementException();
        return new Page<>(
                identityDirectory.accounts().stream()
                        .filter(account -> account.clientId().equals(clientId))
                        .findFirst()
                        .orElseThrow()
                        .credentials());
    }

    @PostMapping("/regions/{region}/instances/{clientId}/credentials/{credentialId}/replacement")
    public ResponseEntity<IdentityDirectory.Issued> replaceRegion(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable String region,
        @PathVariable UUID clientId,
        @PathVariable UUID credentialId
    ) {
        return secret(
                changeRegionalCredentialUseCase.execute(
                    UUID.fromString(jwt.getSubject()),
                    region,
                    clientId,
                    credentialId,
                    true
                ));
    }

    @DeleteMapping("/regions/{region}/instances/{clientId}/credentials/{credentialId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disableRegion(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable String region,
        @PathVariable UUID clientId,
        @PathVariable UUID credentialId
    ) {
        changeRegionalCredentialUseCase.execute(
            UUID.fromString(jwt.getSubject()),
            region,
            clientId,
            credentialId,
            false
        );
    }

    private ResponseEntity<IdentityDirectory.Issued> secret(IdentityDirectory.Issued issued) {
        return ResponseEntity.status(issued.created() ? 201 : 200)
                .cacheControl(CacheControl.noStore())
                .body(issued);
    }

    @ExceptionHandler(EnrollmentCatalog.Denied.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public void forbidden() {}

    @ExceptionHandler(EnrollmentCatalog.Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public void conflict() {}

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public void invalid() {}

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public void missing() {}

    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<Void> remoteFailure(RestClientResponseException error) {
        var status =
                switch (error.getStatusCode().value()) {
                    case 400 -> HttpStatus.BAD_REQUEST;
                    case 404 -> HttpStatus.NOT_FOUND;
                    case 409 -> HttpStatus.CONFLICT;
                    default -> HttpStatus.SERVICE_UNAVAILABLE;
                };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).build();
    }
}
