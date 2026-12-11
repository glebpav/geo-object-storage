package io.geostore.policy.config;

import com.diploma.storagepolicy.application.usecase.revision.CalculateRevisionPolicyUseCase;

import io.geostore.policy.adapter.control.HttpEvaluationCatalog;
import io.geostore.policy.adapter.control.PolicyAccessToken;
import io.geostore.policy.adapter.kafka.EvaluationJobConsumer;
import io.geostore.policy.adapter.scheduling.PolicyScheduler;
import io.geostore.policy.application.usecase.EvaluateRevisionUseCase;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

@Configuration
@ConditionalOnProperty(name = "policy.worker.enabled", havingValue = "true", matchIfMissing = true)
public class PolicyWorkerConfiguration {
    @Bean
    JdkClientHttpRequestFactory policyTransport() {
        var transport =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .connectTimeout(Duration.ofSeconds(3))
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .build());
        transport.setReadTimeout(Duration.ofSeconds(8));
        return transport;
    }

    @Bean
    RestClient policyControlClient(
        @Value("${CONTROL_URL}") URI url,
        JdkClientHttpRequestFactory policyTransport
    ) {
        return RestClient.builder().baseUrl(url).requestFactory(policyTransport).build();
    }

    @Bean
    PolicyAccessToken policyAccessToken(
        @Value("${IDENTITY_URL}") URI identityUrl,
        @Value("${SERVICE_CLIENT_ID}") UUID clientId,
        @Value("${SERVICE_CLIENT_SECRET_FILE}") Path clientSecretFile,
        JdkClientHttpRequestFactory policyTransport
    ) {
        var identity =
                RestClient.builder().baseUrl(identityUrl).requestFactory(policyTransport).build();
        return new PolicyAccessToken(
            identity,
            clientId,
            clientSecretFile,
            Clock.systemUTC()
        );
    }

    @Bean
    EvaluationJobConsumer evaluationJobConsumer(
        @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers,
        ObjectMapper objectMapper,
        RestClient policyControlClient,
        PolicyAccessToken policyAccessToken,
        PolicyScheduler policyScheduler
    ) {
        var catalog = new HttpEvaluationCatalog(
            policyControlClient,
            policyAccessToken
        );
        var evaluateRevisionUseCase =
                new EvaluateRevisionUseCase(
                    catalog,
                    new CalculateRevisionPolicyUseCase()
                );
        return new EvaluationJobConsumer(
            jobId ->
                        policyScheduler.runWithSlot(
                            jobId,
                            () -> evaluateRevisionUseCase.execute(jobId)
                        ),
            objectMapper,
            bootstrapServers
        );
    }
}
