package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.ClientRegistry;
import io.geostore.identity.domain.ClientAccount;
import io.geostore.identity.domain.TokenSecrets;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class ChangeCredentialUseCase {
    private final ClientRegistry clientRegistry;
    private final PasswordEncoder passwordEncoder;

    public ChangeCredentialUseCase(
        ClientRegistry clientRegistry,
        PasswordEncoder passwordEncoder
    ) {
        this.clientRegistry = clientRegistry;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public ClientAccount.Issued execute(
        UUID clientId,
        UUID credentialId,
        boolean replace
    ) {
        clientRegistry.lock(clientId);
        if (!clientRegistry.exists(clientId)
                || !clientRegistry.disableCredential(
                    clientId,
                    credentialId
                )) {
            throw new NoSuchElementException();
        }
        if (!replace) return new ClientAccount.Issued(
            clientId,
            null,
            credentialId,
            null,
            false
        );
        String secret = TokenSecrets.generate();
        var issuedId = clientRegistry.addCredential(
            clientId,
            passwordEncoder.encode(secret)
        );
        return new ClientAccount.Issued(
            clientId,
            null,
            issuedId,
            secret,
            true
        );
    }
}
