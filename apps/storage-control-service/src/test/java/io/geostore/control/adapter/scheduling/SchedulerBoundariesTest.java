package io.geostore.control.adapter.scheduling;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.application.boundary.PolicySettings;
import io.geostore.control.application.boundary.ReplicaLosses;
import io.geostore.control.application.usecase.scheduling.ChangePolicySettingsUseCase;
import io.geostore.control.application.usecase.scheduling.ReportReplicaLossUseCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class SchedulerBoundariesTest {
    @Test
    void anUnconfirmedLossNeverReachesTheCatalog() {
        var replicaLosses = mock(ReplicaLosses.class);
        var report = new ReportReplicaLossUseCase(replicaLosses);
        var confirmation = Instant.now();
        var evidence = new ReplicaLosses.Evidence(
                UUID.randomUUID(),
                "payload",
                "MISSING_KEY",
                confirmation.minusSeconds(1),
                confirmation
        );
        assertThatThrownBy(() -> report.execute(
                "A",
                UUID.randomUUID(),
                evidence
        )).isInstanceOf(ReplicaLosses.InvalidEvidence.class);
        verifyNoInteractions(replicaLosses);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
    void changingConfigurationRequiresPermissionAndWritesOneVersionWithItsSignal() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var mapper = new ObjectMapper();
            var settings = new JdbcPolicySettings(
                    fixture.jdbcClient,
                    mapper,
                    new EvaluationSignals(
                            fixture.jdbcClient,
                            mapper
                    )
            );
            var changePolicySettingsUseCase = new ChangePolicySettingsUseCase(settings);
            var initial = settings.read(PolicySettings.Section.SCHEDULER);
            ObjectNode updated = (ObjectNode) initial.settings().deepCopy();
            updated.put(
                    "batchSize",
                    7
            );
            var command = new PolicySettings.Change(
                    initial.version(),
                    updated
            );
            var actor = UUID.randomUUID();
            assertThatThrownBy(() -> changePolicySettingsUseCase.execute(
                    actor,
                    PolicySettings.Section.SCHEDULER,
                    command
            )).isInstanceOf(AccessDeniedException.class);
            fixture.jdbcClient.sql("INSERT INTO system_grant VALUES (?,'MANAGE_POLICY')").param(actor).update();
            var model = settings.read(PolicySettings.Section.MODEL).settings();
            var saved = fixture.transactionTemplate.execute(tx -> changePolicySettingsUseCase.execute(
                    actor,
                    PolicySettings.Section.SCHEDULER,
                    command
            ));
            assertThat(saved.version()).isEqualTo(initial.version() + 1);
            assertThat(saved.settings().path("batchSize").asInt()).isEqualTo(7);
            assertThat(settings.read(PolicySettings.Section.MODEL).settings()).isEqualTo(model);
            assertThatThrownBy(() -> fixture.transactionTemplate.executeWithoutResult(tx ->
                    changePolicySettingsUseCase.execute(
                        actor,
                        PolicySettings.Section.SCHEDULER,
                        command
                    ))).isInstanceOf(PolicySettings.Conflict.class);
            assertThat(fixture.jdbcClient.sql("SELECT count(*) FROM evaluation_scan WHERE kind='ENVIRONMENT'")
                    .query(Integer.class).single()).isEqualTo(1);
        }
    }
}
