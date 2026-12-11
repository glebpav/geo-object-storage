package io.geostore.policy.adapter.scheduling;

import io.geostore.policy.adapter.control.PolicyAccessToken;
import io.geostore.policy.application.usecase.scheduling.AssessEvaluationTriggerUseCase;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@EnableScheduling
@Configuration
@ConditionalOnProperty(name = "policy.worker.enabled", havingValue = "true", matchIfMissing = true)
public class PolicyClockConfiguration {
    @Bean
    PolicyScheduler policyScheduler(
        PolicyAccessToken policyAccessToken,
        RestClient policyControlClient
    ) {
        return new PolicyScheduler(
            new AssessEvaluationTriggerUseCase(),
            policyAccessToken,
            policyControlClient
        );
    }
}
