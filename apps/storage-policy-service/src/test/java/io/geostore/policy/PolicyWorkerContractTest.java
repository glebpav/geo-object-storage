package io.geostore.policy;

import com.diploma.storagepolicy.application.usecase.revision.CalculateRevisionPolicyUseCase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.geostore.policy.adapter.control.HttpEvaluationCatalog;
import io.geostore.policy.adapter.control.PolicyAccessToken;
import io.geostore.policy.application.usecase.EvaluateRevisionUseCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyWorkerContractTest {
    @TempDir Path temp;
    private final JsonMapper jsonMapper = new JsonMapper();

    @Test
    void commitsTargetSnapshotAndFindsOriginalResultAfterUncertainResponse() throws Exception {
        var server = HttpServer.create(
            new InetSocketAddress(
                "127.0.0.1",
                0
            ),
            0
        );
        UUID job = UUID.randomUUID();
        UUID snapshot = UUID.randomUUID();
        UUID source = UUID.randomUUID();
        var tokenCalls = new AtomicInteger();
        var postCalls = new AtomicInteger();
        var form = new AtomicReference<String>();
        var input = new AtomicReference<String>();
        var submit = new AtomicReference<String>();
        server.createContext(
            "/oauth2/token",
            exchange -> {
            form.set(new String(
                exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8
            ));
            int n = tokenCalls.incrementAndGet();
            reply(
                exchange,
                200,
                """
                    {"access_token":"ticket-%d","expires_in":600,"token_type":"Bearer"}
                    """.formatted(n)
            );
        }
        );
        server.createContext(
            "/internal/v1/evaluations/" + job + "/input",
            exchange -> {
            if (!"Bearer ticket-2".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(
                    exchange,
                    401,
                    ""
                );
                return;
            }
            if (postCalls.get() != 0) {
                reply(
                    exchange,
                    204,
                    null
                );
                return;
            }
            reply(
                exchange,
                200,
                input.get()
            );
        }
        );
        server.createContext(
            "/internal/v1/evaluations/" + job + "/result",
            exchange -> {
            postCalls.incrementAndGet();
            submit.set(new String(
                exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8
            ));
            reply(
                exchange,
                503,
                ""
            );
        }
        );
        input.set("""
                {"snapshotId":"%s","input":{
                  "sourceBytes":123,"minReplicas":2,"maxReplicas":2,
                  "regions":[{"code":"A","allowed":true,"writable":true,"freeBytes":1024,
                              "storageCostPerGb":1,"availability":0.99,"cpuCostUnit":1},
                             {"code":"B","allowed":true,"writable":true,"freeBytes":1024,
                              "storageCostPerGb":1,"availability":0.99,"cpuCostUnit":1}],
                  "copies":[{"region":"A","representationId":"%s","profile":"NONE","encodedBytes":123}],
                  "links":[{"sourceRegion":"A","targetRegion":"B","latencyMs":20,"transferCostPerGb":0.1}],
                  "classHistory":[],"minHistoryObjectHours":1,"profiles":[{"code":"NONE","ratio":1,"compressionCpuCost":0,
                          "decompressionCpuCost":0,"decompressionLatencyMs":0,"complexity":0}],
                  "parameters":null,"latencySlaMs":100,"availabilityRequirement":0.99
                }}
                """.formatted(
                    snapshot,
                    source
                ));
        server.start();
        try {
            Path secret = Files.writeString(
                temp.resolve("client-secret"),
                "test credential"
            );
            var restClient = RestClient.create("http://127.0.0.1:" + server.getAddress().getPort());
            var token = new PolicyAccessToken(
                restClient,
                UUID.randomUUID(),
                secret,
                Clock.systemUTC()
            );
            var useCase = new EvaluateRevisionUseCase(
                new HttpEvaluationCatalog(
                    restClient,
                    token
                ),
                new CalculateRevisionPolicyUseCase()
            );
            assertThatThrownBy(() -> useCase.execute(job)).isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
            useCase.execute(job);
            assertThat(postCalls).hasValue(1);
            assertThat(tokenCalls).hasValue(2);
            assertThat(form.get()).contains(
                "audience=geo-internal",
                "grant_type=client_credentials"
            );
            var submission = jsonMapper.readTree(submit.get());
            assertThat(submission.path("snapshotId").asString()).isEqualTo(snapshot.toString());
            assertThat(submission.path("targets").get(1).path("sourceRepresentationId").asString())
                    .isEqualTo(source.toString());
            assertThat(submission.path("demandSource").asString()).isEqualTo("UNKNOWN");
        } finally {
            server.stop(0);
        }
    }

    private static void reply(
        HttpExchange exchange,
        int code,
        String body
    ) throws IOException {
        exchange.getResponseHeaders().set(
            "Content-Type",
            "application/json"
        );
        if (body == null) {
            exchange.sendResponseHeaders(
                code,
                -1
            );
        } else {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(
                code,
                bytes.length
            );
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }
}
