package io.geostore.control.adapter.scheduling;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.adapter.console.JdbcPlacementConsole;
import io.geostore.control.adapter.persistence.PolicyInputs;
import io.geostore.control.adapter.persistence.PolicySteps;
import io.geostore.control.adapter.persistence.PostgresEvaluations;
import io.geostore.control.application.boundary.PolicyDemandSource;
import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class DemandPolicyPostgresTest {
    private static final UUID STANDARD = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private final OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
    private final UUID owner = UUID.randomUUID();
    private final UUID bucket = UUID.randomUUID();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private ControlPostgresFixture fixture;
    private JdbcClient jdbcClient;
    private DemandRepository demandRepository;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new ControlPostgresFixture();
        jdbcClient = fixture.jdbcClient;
        demandRepository = new DemandRepository(
                jdbcClient,
                objectMapper
        );
        jdbcClient.sql("INSERT INTO region VALUES ('A','https://a.example','SERVING',1)").update();
        jdbcClient.sql("INSERT INTO demand_coverage VALUES ('A',?,?)").params(
                end.minusHours(4),
                end
        ).update();
        jdbcClient.sql("INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision) VALUES (?,'test',?,?,now(),1)")
                .params(
                        bucket,
                        owner,
                        UUID.randomUUID()
                ).update();
        jdbcClient.sql("INSERT INTO bucket_grant VALUES (?,?,'BUCKET_ADMIN')").params(
                bucket,
                owner
        ).update();
    }

    @AfterEach
    void cleanup() {
        if (fixture != null) fixture.close();
    }

    @Test
    void historyCountsOnlyCoveredTimeInEachAssignedClassIncludingQuietFiles() {
        var assigned = UUID.randomUUID();
        jdbcClient.sql("INSERT INTO storage_class VALUES (?,'archive')").param(assigned).update();
        jdbcClient.sql("INSERT INTO storage_class_version VALUES (?,1,1,2,'A',true)").param(assigned).update();
        var example = publish(
                "example",
                end.minusHours(1)
        );
        var quiet = publish(
                "quiet",
                end.minusHours(1)
        );
        var query = publish(
                "new",
                end
        );
        var console = new JdbcPlacementConsole(
                jdbcClient,
                mock(OperationalHistory.class),
                new EvaluationSignals(
                        jdbcClient,
                        objectMapper
                )
        );
        for (var entry : Map.of(
                "example",
                example,
                "quiet",
                quiet
        ).entrySet()) {
            fixture.transactionTemplate.executeWithoutResult(status -> console.assign(
                    owner,
                    bucket,
                    entry.getKey(),
                    entry.getValue(),
                    assigned
            ));
            // Move the two captured memberships onto the deterministic first-hour observation window.
            jdbcClient.sql("""
                    UPDATE revision_class_interval SET started_at=?,ended_at=?
                    WHERE revision_id=? AND class_id=?
                    """).params(
                        end.minusHours(1),
                        end.minusMinutes(30),
                        entry.getValue(),
                        STANDARD
                    ).update();
            jdbcClient.sql("UPDATE revision_class_interval SET started_at=? WHERE revision_id=? AND class_id=?")
                    .params(
                            end.minusMinutes(30),
                            entry.getValue(),
                            assigned
                    ).update();
        }
        recordRead(
                example,
                end.minusMinutes(45)
        );
        recordRead(
                example,
                end.minusMinutes(30)
        );
        recordRead(
                example,
                end.minusMinutes(5)
        );
        var history = demandRepository.facts(
                UUID.randomUUID(),
                query,
                assigned
        );
        assertThat(history.objectHours()).isEqualTo(1d);
        assertThat(history.historyReads()).containsExactlyEntriesOf(Map.of(
                "A",
                2L
        ));
        var original = demandRepository.facts(
                UUID.randomUUID(),
                query,
                STANDARD
        );
        assertThat(original.objectHours()).isEqualTo(1d);
        assertThat(original.historyReads()).containsExactlyEntriesOf(Map.of(
                "A",
                1L
        ));
    }

    @Test
    void jobSnapshotUsesItsFrozenSmoothedDemandInsteadOfLatestRawWindow() {
        var revision = publish(
                "smoothed",
                end.minusHours(2)
        );
        recordRead(
                revision,
                end.minusMinutes(20)
        );
        var job = UUID.randomUUID();
        jdbcClient.sql("""
                INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,cause,state,requested_at)
                VALUES (?,?,?,1,1,'INTENSITY','QUEUED',?)
                """).params(
                    job,
                    revision,
                    STANDARD,
                    end
                ).update();
        var decision = objectMapper.createObjectNode();
        decision.putObject("rates").put(
                "A",
                4d
        );
        decision.put(
                "windowEnd",
                end.toString()
        );
        jdbcClient.sql("""
                INSERT INTO evaluation_signal(signal_id,revision_id,kind,config_version,requested_at,snapshot,decision,status)
                VALUES (?,?,'CLOCK',1,?,'{"window":{"complete":true}}',?::jsonb,'REGISTERED')
                """).params(
                    job,
                    revision,
                    end,
                    decision.toString()
                ).update();
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton(
                "demandRepository",
                demandRepository
        );
        var evaluations = new PostgresEvaluations(
                jdbcClient,
                new PolicyInputs(
                        jdbcClient,
                        beans.getBeanProvider(PolicyDemandSource.class)
                ),
                mock(PolicySteps.class),
                objectMapper
        );
        var first = fixture.transactionTemplate.execute(status -> evaluations.snapshot(job));
        assertThat(first.input().path("observedReadsPerHour").path("A").asDouble()).isEqualTo(4d);
        var raw = demandRepository.facts(
                UUID.randomUUID(),
                revision,
                STANDARD
        );
        assertThat(raw.observedRates()).containsEntry(
                "A",
                1d
        );
        recordRead(
                revision,
                end.minusMinutes(3)
        );
        var replayed = fixture.transactionTemplate.execute(status -> evaluations.snapshot(job));
        assertThat(replayed.snapshotId()).isEqualTo(first.snapshotId());
        assertThat(replayed.input().path("observedReadsPerHour").path("A").asDouble()).isEqualTo(4d);
        var incomplete = UUID.randomUUID();
        jdbcClient.sql("""
                INSERT INTO evaluation_signal(signal_id,revision_id,kind,config_version,requested_at,snapshot,decision,status)
                VALUES (?,?,'CLOCK',1,?,'{"window":{"complete":false}}',?::jsonb,'REGISTERED')
                """).params(
                    incomplete,
                    revision,
                    end,
                    decision.toString()
                ).update();
        assertThat(demandRepository.facts(
                incomplete,
                revision,
                STANDARD
        ).complete()).isFalse();
    }

    private UUID publish(
            String key,
            OffsetDateTime published
    ) {
        var revision = UUID.randomUUID();
        jdbcClient.sql("INSERT INTO object_head VALUES (?,?,null,1,?)").params(
                bucket,
                key,
                STANDARD
        ).update();
        jdbcClient.sql("INSERT INTO object_revision VALUES (?,?,?,10,'text/plain','checksum',?)").params(
                revision,
                bucket,
                key,
                published
        ).update();
        jdbcClient.sql("UPDATE object_head SET current_revision_id=? WHERE bucket_id=? AND object_key=?").params(
                revision,
                bucket,
                key
        ).update();
        return revision;
    }

    private void recordRead(
            UUID revision,
            OffsetDateTime at
    ) {
        jdbcClient.sql("INSERT INTO demand_read VALUES (?,?,?,'A',?,?)").params(
                owner,
                UUID.randomUUID(),
                revision,
                at,
                at
        ).update();
    }
}
