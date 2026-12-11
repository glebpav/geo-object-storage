package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.ClientRegistry;
import io.geostore.identity.domain.ClientAccount;
import io.geostore.identity.domain.TokenSecrets;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class IssueClientCredentialUseCase {
    private final ClientRegistry clientRegistry;
    private final PasswordEncoder passwordEncoder;

    public IssueClientCredentialUseCase(
        ClientRegistry clientRegistry,
        PasswordEncoder passwordEncoder
    ) {
        this.clientRegistry = clientRegistry;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public ClientAccount.Issued execute(
        UUID clientId,
        UUID requestId
    ) {
        if (requestId == null) throw new IllegalArgumentException("Request ID required");
        if (!clientRegistry.exists(clientId)) throw new NoSuchElementException();
        UUID id =
                UUID.nameUUIDFromBytes(
                        ("issue:" + clientId + ":" + requestId).getBytes(StandardCharsets.UTF_8));
        String secret = TokenSecrets.generate();
        boolean inserted =
                clientRegistry.issueCredential(
                    clientId,
                    id,
                    passwordEncoder.encode(secret)
                );
        return new ClientAccount.Issued(
            clientId,
            null,
            id,
            inserted ? secret : null,
            inserted
        );
    }
}
