package io.geostore.identity.adapter.web;

import io.geostore.identity.application.boundary.ClientRegistry;
import io.geostore.identity.application.boundary.GrantRepository;
import io.geostore.identity.application.usecase.ChangeCredentialUseCase;
import io.geostore.identity.application.usecase.IssueClientCredentialUseCase;
import io.geostore.identity.application.usecase.RegisterClientUseCase;
import io.geostore.identity.config.IdentitySettings;
import io.geostore.identity.domain.ClientAccount;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@RestController
@RequestMapping("/v1/clients")
public class ClientAdminController {
    private final ClientRegistry clientRegistry;
    private final GrantRepository grantRepository;
    private final RegisterClientUseCase registerClientUseCase;
    private final ChangeCredentialUseCase changeCredentialUseCase;
    private final IssueClientCredentialUseCase issueClientCredentialUseCase;
    private final IdentitySettings identitySettings;

    public ClientAdminController(
        ClientRegistry clientRegistry,
        GrantRepository grantRepository,
        RegisterClientUseCase registerClientUseCase,
        ChangeCredentialUseCase changeCredentialUseCase,
        IssueClientCredentialUseCase issueClientCredentialUseCase,
        IdentitySettings identitySettings
    ) {
        this.clientRegistry = clientRegistry;
        this.grantRepository = grantRepository;
        this.registerClientUseCase = registerClientUseCase;
        this.changeCredentialUseCase = changeCredentialUseCase;
        this.identitySettings = identitySettings;
        this.issueClientCredentialUseCase = issueClientCredentialUseCase;
    }

    public record Accounts(List<ClientAccount> items) {}

    @GetMapping
    public Accounts list(@AuthenticationPrincipal Jwt jwt) {
        authorize(jwt);
        return new Accounts(clientRegistry.accounts());
    }

    @PostMapping
    public ResponseEntity<ClientAccount.Issued> register(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody ClientRegistry.Registration registration
    ) {
        authorize(jwt);
        var result = registerClientUseCase.execute(registration);
        return ResponseEntity.status(result.created() ? 201 : 200)
                .cacheControl(CacheControl.noStore())
                .body(result);
    }

    public record Issue(UUID requestId) {}

    @PostMapping("/{clientId}/credentials")
    public ResponseEntity<ClientAccount.Issued> issue(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID clientId,
        @RequestBody Issue issue
    ) {
        authorize(jwt);
        var result = issueClientCredentialUseCase.execute(
            clientId,
            issue.requestId()
        );
        return ResponseEntity.status(result.created() ? 201 : 200)
                .cacheControl(CacheControl.noStore())
                .body(result);
    }

    @PostMapping("/{clientId}/credentials/{credentialId}/replacement")
    public ResponseEntity<ClientAccount.Issued> rotate(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID clientId,
        @PathVariable UUID credentialId
    ) {
        authorize(jwt);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(changeCredentialUseCase.execute(
                    clientId,
                    credentialId,
                    true
                ));
    }

    @DeleteMapping("/{clientId}/credentials/{credentialId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(
        @AuthenticationPrincipal Jwt jwt,
        @PathVariable UUID clientId,
        @PathVariable UUID credentialId
    ) {
        authorize(jwt);
        changeCredentialUseCase.execute(
            clientId,
            credentialId,
            false
        );
    }

    private void authorize(Jwt jwt) {
        var subject = UUID.fromString(jwt.getSubject());
        if (subject.equals(identitySettings.adminId())) return;
        var client = grantRepository.findClient(UUID.fromString(jwt.getClaimAsString("client_id")));
        if (client.isEmpty()
                || !subject.equals(client.get().subject())
                || !"geo-identity".equals(client.get().audience())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public void invalid() {}

    @ExceptionHandler(RegisterClientUseCase.RegistrationConflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public void conflict() {}

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public void missing() {}
}
