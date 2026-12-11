package io.geostore.identity;

import io.geostore.identity.application.boundary.GrantRepository;
import io.geostore.identity.application.usecase.CanAdministerClientsUseCase;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CanAdministerClientsUseCaseTest {
    @Test
    void distinguishesTheAdministratorAndRegisteredIdentityClients() {
        var grantRepository = mock(GrantRepository.class);
        var useCase = new CanAdministerClientsUseCase(grantRepository);
        UUID administrator = UUID.randomUUID();
        assertThat(useCase.execute(
                administrator,
                administrator,
                null
        )).isTrue();
        verifyNoInteractions(grantRepository);
        UUID service = UUID.randomUUID();
        UUID client = UUID.randomUUID();
        when(grantRepository.findClient(client)).thenReturn(Optional.of(new GrantRepository.Client(
                client,
                service,
                "geo-identity",
                null
        )));
        assertThat(useCase.execute(
                service,
                administrator,
                client.toString()
        )).isTrue();
        assertThat(useCase.execute(
                UUID.randomUUID(),
                administrator,
                client.toString()
        )).isFalse();
    }
}
