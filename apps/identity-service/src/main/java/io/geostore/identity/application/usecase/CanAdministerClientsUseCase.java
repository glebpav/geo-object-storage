package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.GrantRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class CanAdministerClientsUseCase {
    private final GrantRepository grantRepository;

    public CanAdministerClientsUseCase(GrantRepository grantRepository) {
        this.grantRepository = grantRepository;
    }

    public boolean execute(
            UUID actor,
            UUID administrator,
            String clientId
    ) {
        if (actor.equals(administrator)) return true;
        if (clientId == null) return false;
        return grantRepository.findClient(UUID.fromString(clientId))
                .filter(client -> actor.equals(client.subject()) && "geo-identity".equals(client.audience()))
                .isPresent();
    }
}
