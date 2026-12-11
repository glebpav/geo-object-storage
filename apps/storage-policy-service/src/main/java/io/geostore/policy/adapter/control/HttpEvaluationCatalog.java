package io.geostore.policy.adapter.control;

import com.diploma.storagepolicy.domain.revision.DemandEstimate;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyResult;

import io.geostore.policy.application.boundary.EvaluationCatalog;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public final class HttpEvaluationCatalog implements EvaluationCatalog {
    private final RestClient controlRestClient;
    private final PolicyAccessToken policyAccessToken;

    public HttpEvaluationCatalog(
        RestClient controlRestClient,
        PolicyAccessToken policyAccessToken
    ) {
        this.controlRestClient = controlRestClient;
        this.policyAccessToken = policyAccessToken;
    }

    @Override
    public Optional<Snapshot> load(UUID jobId) {
        var response =
                authenticated(
                        token ->
                                controlRestClient
                                        .get()
                                        .uri(
                                            "/internal/v1/evaluations/{id}/input",
                                            jobId
                                        )
                                        .headers(headers -> headers.setBearerAuth(token))
                                        .retrieve()
                                        .toEntity(Snapshot.class));
        if (response.getStatusCode() == HttpStatus.NO_CONTENT) {
            return Optional.empty();
        }
        if (response.getStatusCode() != HttpStatus.OK || response.getBody() == null) {
            throw new IllegalStateException("Unexpected catalog input response");
        }
        return Optional.of(response.getBody());
    }

    @Override
    public void record(
        UUID jobId,
        UUID snapshotId,
        RevisionPolicyResult result
    ) {
        var command =
                new Submission(
                    snapshotId,
                    result.targets(),
                    result.remainingDeficit(),
                    result.demandSource(),
                    result.cost(),
                    result.reason()
                );
        var response =
                authenticated(
                        token ->
                                controlRestClient
                                        .post()
                                        .uri(
                                            "/internal/v1/evaluations/{id}/result",
                                            jobId
                                        )
                                        .headers(headers -> headers.setBearerAuth(token))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .body(command)
                                        .retrieve()
                                        .toBodilessEntity());
        if (response.getStatusCode() != HttpStatus.OK
                && response.getStatusCode() != HttpStatus.NO_CONTENT) {
            throw new IllegalStateException("Catalog did not confirm a durable outcome");
        }
    }

    private <T> T authenticated(Function<String, T> call) {
        String token = policyAccessToken.current();
        try {
            return call.apply(token);
        } catch (HttpClientErrorException.Unauthorized e) {
            policyAccessToken.invalidate(token);
            return call.apply(policyAccessToken.current());
        }
    }

    private record Submission(
            UUID snapshotId,
            List<RevisionPolicyResult.Target> targets,
            int remainingDeficit,
            DemandEstimate.Source demandSource,
            Double cost,
            String reason) {}
}
