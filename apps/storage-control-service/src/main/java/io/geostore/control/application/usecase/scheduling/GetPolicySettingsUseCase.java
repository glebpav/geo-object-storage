package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.PolicySettings;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class GetPolicySettingsUseCase {
    private final PolicySettings policySettings;

    public GetPolicySettingsUseCase(PolicySettings policySettings) {
        this.policySettings = policySettings;
    }

    public PolicySettings.Configuration execute(
        UUID actor,
        PolicySettings.Section section
    ) {
        policySettings.requireAdministrator(actor);
        return policySettings.read(section);
    }
}
