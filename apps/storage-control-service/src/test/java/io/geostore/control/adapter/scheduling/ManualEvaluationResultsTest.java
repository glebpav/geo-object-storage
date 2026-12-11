package io.geostore.control.adapter.scheduling;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.adapter.console.JdbcPlacementConsole;
import io.geostore.control.adapter.consoleadmin.JdbcOperationalHistory;
import io.geostore.control.adapter.persistence.CatalogOutbox;
import io.geostore.control.application.boundary.EvaluationRequests;
import io.geostore.control.application.boundary.EvaluationSlots;
import io.geostore.control.application.usecase.scheduling.ClaimEvaluationSlotUseCase;
import io.geostore.control.application.usecase.scheduling.ReleaseEvaluationSlotUseCase;
import io.geostore.control.application.usecase.scheduling.GetEvaluationRequestUseCase;
import io.geostore.control.application.usecase.scheduling.RequestEvaluationUseCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class ManualEvaluationResultsTest {
    @Test
    void manualRequestLeadsToItsOwnJobAndOperation() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var jdbc = fixture.jdbcClient;
            var mapper = new ObjectMapper();
            var signals = new EvaluationSignals(
                jdbc,
                mapper
            );
            var requests = new JdbcEvaluationRequests(
                    jdbc,
                    signals
            );
            var settings = new JdbcPolicySettings(
                    jdbc,
                    mapper,
                    signals
            );
            var requestEvaluationUseCase = new RequestEvaluationUseCase(
                    settings,
                    requests
            );
            var getEvaluationRequestUseCase = new GetEvaluationRequestUseCase(
                    settings,
                    requests
            );
            var actor = UUID.randomUUID();
            var request = UUID.randomUUID();
            var bucket = UUID.randomUUID();
            var revision = UUID.randomUUID();
            var storageClass = UUID.fromString("10000000-0000-4000-8000-000000000001");
            jdbc.sql("INSERT INTO system_grant VALUES (?,'MANAGE_POLICY')").param(actor).update();
            jdbc.sql("""
                    INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision)
                    VALUES (?,'audit',?,?,now(),1)
                    """).params(
                        bucket,
                        actor,
                        UUID.randomUUID()
                    ).update();
            jdbc.sql("INSERT INTO object_head VALUES (?,'file',null,1,?)").params(
                bucket,
                storageClass
            ).update();
            jdbc.sql("INSERT INTO object_revision VALUES (?,?,'file',1,'text/plain','sha',now())").params(
                revision,
                bucket
            ).update();
            jdbc.sql("UPDATE object_head SET current_revision_id=? WHERE bucket_id=?").params(
                revision,
                bucket
            ).update();
            fixture.transactionTemplate.executeWithoutResult(tx -> {
                var created = requestEvaluationUseCase.execute(
                    actor,
                    new EvaluationRequests.Manual(
                        request,
                        null,
                        storageClass,
                        null
                    )
                ).orElseThrow();
                assertThat(created.status()).isEqualTo("PENDING");
                signals.advance();
            });
            var before = getEvaluationRequestUseCase.execute(
                actor,
                request,
                null
            ).orElseThrow();
            assertThat(before.status()).isEqualTo("SCANNED");
            assertThat(before.items()).singleElement().satisfies(item -> {
                assertThat(item.revisionId()).isEqualTo(revision);
                assertThat(item.jobId()).isNull();
            });
            var job = EvaluationSignals.id(request + "/" + revision);
            var jobs = new EvaluationJobRegistrar(
                jdbc,
                new CatalogOutbox(
                    jdbc,
                    mapper
                )
            );
            fixture.transactionTemplate.executeWithoutResult(tx -> jobs.register(
                job,
                revision,
                1,
                List.of("MANUAL")
            ));
            var slots = new JdbcEvaluationSlots(jdbc);
            var claim = new ClaimEvaluationSlotUseCase(slots);
            var claimId = UUID.randomUUID();
            var otherClaim = UUID.randomUUID();
            for (int attempt = 0; attempt < 2; attempt++) {
                fixture.transactionTemplate.executeWithoutResult(tx -> claim.execute(
                    claimId,
                    job
                ));
            }
            assertThatThrownBy(() -> fixture.transactionTemplate.executeWithoutResult(tx -> claim.execute(
                otherClaim,
                job
            ))).isInstanceOf(EvaluationSlots.Occupied.class);
            new ReleaseEvaluationSlotUseCase(slots).execute(claimId);
            fixture.transactionTemplate.executeWithoutResult(tx -> claim.execute(
                otherClaim,
                job
            ));
            var after = getEvaluationRequestUseCase.execute(
                actor,
                request,
                null
            ).orElseThrow();
            assertThat(after.items()).singleElement().satisfies(item -> {
                assertThat(item.jobId()).isEqualTo(job);
                assertThat(item.status()).isEqualTo("QUEUED");
            });
            assertThat(requests.find(
                actor,
                request,
                revision
            ).orElseThrow().items()).isEmpty();
            var other = UUID.randomUUID();
            assertThat(requests.find(
                other,
                request,
                null
            )).isEmpty();
            var console = new JdbcPlacementConsole(
                jdbc,
                new JdbcOperationalHistory(jdbc),
                signals
            );
            assertThat(console.operation(
                actor,
                job
            ).initiator()).isEqualTo(actor.toString());
            assertThatThrownBy(() -> console.operation(
                other,
                job
            )).isInstanceOf(AccessDeniedException.class);
        }
    }
}
