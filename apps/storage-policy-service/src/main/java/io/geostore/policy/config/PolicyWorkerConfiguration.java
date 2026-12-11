package io.geostore.policy.config;

import com.diploma.storagepolicy.application.usecase.revision.CalculateRevisionPolicyUseCase;
import io.geostore.policy.adapter.control.HttpEvaluationCatalog;
import io.geostore.policy.adapter.control.PolicyAccessToken;
import io.geostore.policy.adapter.kafka.EvaluationJobConsumer;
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
    EvaluationJobConsumer evaluationJobConsumer(
        @Value("${CONTROL_URL}") URI controlUrl,
        @Value("${IDENTITY_URL}") URI identityUrl,
        @Value("${SERVICE_CLIENT_ID}") UUID clientId,
        @Value("${SERVICE_CLIENT_SECRET_FILE}") Path clientSecretFile,
        @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers,
        ObjectMapper objectMapper
    ) {
        var transport = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build());
        transport.setReadTimeout(Duration.ofSeconds(8));
        var identity = RestClient.builder().baseUrl(identityUrl).requestFactory(transport).build();
        var control = RestClient.builder().baseUrl(controlUrl).requestFactory(transport).build();
        var credentials = new PolicyAccessToken(
            identity,
            clientId,
            clientSecretFile,
            Clock.systemUTC()
        );
        var catalog = new HttpEvaluationCatalog(
            control,
            credentials
        );
        var evaluateRevisionUseCase = new EvaluateRevisionUseCase(
            catalog,
            new CalculateRevisionPolicyUseCase()
        );
        return new EvaluationJobConsumer(
            evaluateRevisionUseCase,
            objectMapper,
            bootstrapServers
        );
    }
}
