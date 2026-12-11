package io.geostore.identity.application.usecase;

import io.geostore.identity.application.boundary.ClientRegistry;
import io.geostore.identity.domain.ClientAccount;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ListClientAccountsUseCase {
    private final ClientRegistry clientRegistry;

    public ListClientAccountsUseCase(ClientRegistry clientRegistry) {
        this.clientRegistry = clientRegistry;
    }

    public List<ClientAccount> execute() {
        return clientRegistry.accounts();
    }
}
