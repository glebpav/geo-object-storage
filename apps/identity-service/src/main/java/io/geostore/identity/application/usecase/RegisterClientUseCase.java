package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.ClientRegistry;
import io.geostore.identity.domain.ClientAccount;
import io.geostore.identity.domain.TokenSecrets;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class RegisterClientUseCase {
    private final ClientRegistry clientRegistry;
    private final PasswordEncoder passwordEncoder;

    public RegisterClientUseCase(
        ClientRegistry clientRegistry,
        PasswordEncoder passwordEncoder
    ) {
        this.clientRegistry = clientRegistry;
        this.passwordEncoder = passwordEncoder;
    }

    public static final class RegistrationConflict extends RuntimeException {}

    @Transactional
    public ClientAccount.Issued execute(ClientRegistry.Registration registration) {
        if (registration.registrationId() == null
                || registration.displayName() == null
                || registration.displayName().isBlank()
                || registration.displayName().length() > 128) {
            throw new IllegalArgumentException("Invalid account name or registration ID");
        }
        String audience =
                switch (registration.kind() == null ? "" : registration.kind()) {
                    case "APPLICATION" -> "geo-storage";
                    case "INSTANCE" -> "geo-internal";
                    default -> throw new IllegalArgumentException("Invalid account kind");
                };
        if (!audience.equals(registration.audience()))
            throw new IllegalArgumentException("Invalid audience");
        clientRegistry.lock(registration.registrationId());
        var existing = clientRegistry.registered(registration.registrationId());
        if (existing.isPresent()) {
            var account = existing.get();
            if (!account.displayName().equals(registration.displayName())
                    || !account.kind().equals(registration.kind())
                    || !account.audience().equals(audience)) throw new RegistrationConflict();
            return new ClientAccount.Issued(
                account.clientId(),
                account.subjectId(),
                null,
                null,
                false
            );
        }
        UUID clientId = UUID.randomUUID();
        UUID subject = UUID.randomUUID();
        clientRegistry.register(
            clientId,
            subject,
            registration
        );
        String secret = TokenSecrets.generate();
        var credential = clientRegistry.addCredential(
            clientId,
            passwordEncoder.encode(secret)
        );
        return new ClientAccount.Issued(
            clientId,
            subject,
            credential,
            secret,
            true
        );
    }
}
