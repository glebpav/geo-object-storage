package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.ReadObservations;

import static org.assertj.core.api.Assertions.assertThat;

import io.geostore.control.adapter.persistence.CatalogOutbox;
import io.geostore.control.application.boundary.ReplicaLosses;
import io.geostore.control.application.usecase.scheduling.ReportReplicaLossUseCase;

import liquibase.integration.spring.SpringLiquibase;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class SchedulerPostgresTest {
    @Test
    void concurrentRegistrationAndReplayedTelemetryPreserveOneLogicalOutcome() throws Exception {
        var url = System.getenv("SCHEDULER_TEST_JDBC_URL");
        var password = System.getenv("SCHEDULER_TEST_DB_PASSWORD");
        var admin = JdbcClient.create(new DriverManagerDataSource(
            url,
            "postgres",
            password
        ));
        String schema = "scheduler_test_" + UUID.randomUUID().toString().replace(
            "-",
            ""
        );
        admin.sql("CREATE SCHEMA " + schema).update();
        var database =
                new DriverManagerDataSource(
                    url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                    "postgres",
                    password
                );
        try {
            for (String name :
                    List.of(
                        "001-region",
                        "002-access",
                        "003-publication",
                        "006-policy",
                        "013-scheduling",
                        "029-manual-results",
                        "027-demand-class-intervals"
                    )) {
                var migration = new SpringLiquibase();
                migration.setDataSource(database);
                migration.setChangeLog("classpath:/db/changelog/" + name + ".yaml");
                migration.afterPropertiesSet();
            }
            var sql = JdbcClient.create(database);
            var transactions = new TransactionTemplate(new DataSourceTransactionManager(database));
            var mapper = new ObjectMapper();
            var demand = new DemandRepository(
                sql,
                mapper
            );
            var signals = new EvaluationSignals(
                sql,
                mapper
            );
            var jobs = new EvaluationJobRegistrar(
                sql,
                new CatalogOutbox(
                    sql,
                    mapper
                )
            );
            var catalog = new SchedulingCatalog(
                sql,
                mapper,
                signals,
                jobs,
                demand
            );
            var policy = UUID.fromString("10000000-0000-4000-8000-000000000001");
            var bucket = UUID.randomUUID();
            var owner = UUID.randomUUID();
            var revision = UUID.randomUUID();
            sql.sql(
                            "INSERT INTO region VALUES"
                                + " ('A','https://a.invalid','SERVING',1),('B','https://b.invalid','SERVING',1)")
                    .update();
            sql.sql("INSERT INTO bucket VALUES (?,'test',?,?,now(),1)")
                    .params(
                        bucket,
                        owner,
                        UUID.randomUUID()
                    )
                    .update();
            sql.sql("INSERT INTO object_head VALUES (?,'key',null,1,?)")
                    .params(
                        bucket,
                        policy
                    )
                    .update();
            sql.sql(
                            "INSERT INTO object_revision VALUES (?,?,"
                                    + " 'key',10,'text/plain','checksum',now()-interval '3 hours')")
                    .params(
                        revision,
                        bucket
                    )
                    .update();
            sql.sql("UPDATE object_head SET current_revision_id=? WHERE bucket_id=?")
                    .params(
                        revision,
                        bucket
                    )
                    .update();
            UUID eventId = UUID.randomUUID();
            signals.changedRevision(
                revision,
                eventId
            );
            var envelope =
                    transactions.execute(status -> catalog.pending()).stream()
                            .filter(e -> e.signalId().equals(eventId))
                            .findFirst()
                            .orElseThrow();
            assertThat(envelope.signal().path("events").toString())
                    .contains("CONSTRAINT_VIOLATION");
            for (String counter : List.of("intensityStreak", "geographyStreak", "quietSeconds")) {
                assertThat(envelope.signal().get(counter).intValue()).isZero();
            }
            assertThat(envelope.signal().get("notifiedIdle").booleanValue()).isFalse();
            var decision =
                    mapper.readTree(
                            """
                            {"reasons":["CONSTRAINT_VIOLATION"],"rates":null,"intensityStreak":0,
                             "geographyStreak":0,"quietSeconds":0,"notifiedIdle":false,"windowEnd":null}
                            """);
            Runnable submit =
                    () ->
                            transactions.executeWithoutResult(
                                    status -> catalog.apply(
                                        eventId,
                                        decision
                                    ));
            try (var concurrent = Executors.newVirtualThreadPerTaskExecutor()) {
                var a = concurrent.submit(submit);
                var b = concurrent.submit(submit);
                a.get();
                b.get();
            }
            assertThat(
                            sql.sql("SELECT count(*) FROM evaluation_job WHERE job_id=?")
                                    .param(eventId)
                                    .query(Integer.class)
                                    .single())
                    .isOne();
            assertThat(
                            sql.sql("SELECT count(*) FROM outbox WHERE destination='model.jobs'")
                                    .query(Integer.class)
                                    .single())
                    .isOne();
            var ended = Instant.now();
            var start = ended.minusSeconds(7200);
            var readId = UUID.randomUUID();
            var origin =
                    new ReadObservations.Event(
                        revision,
                        owner,
                        readId,
                        "ORIGIN",
                        ended.minusSeconds(30),
                        null
                    );
            var served =
                    new ReadObservations.Event(
                        revision,
                        owner,
                        readId,
                        "SERVED",
                        ended.minusSeconds(20),
                        null
                    );
            demand.ingest(
                "B",
                new ReadObservations.Batch(
                    start,
                    ended,
                    List.of(served)
                )
            );
            assertThat(demand.facts(
                UUID.randomUUID(),
                revision,
                policy
            ).complete()).isFalse();
            demand.ingest(
                "A",
                new ReadObservations.Batch(
                    start,
                    ended,
                    List.of(origin)
                )
            );
            demand.ingest(
                "B",
                new ReadObservations.Batch(
                    start,
                    ended,
                    List.of(served)
                )
            );
            assertThat(demand.facts(
                UUID.randomUUID(),
                revision,
                policy
            ).observedRates()).isEqualTo(Map.of(
                "A",
                1d
            ));
            assertThat(demand.facts(
                UUID.randomUUID(),
                revision,
                policy
            ).complete()).isTrue();
            assertThat(demand.modelConfig(1).parameters()).containsEntry(
                "latencyWeight",
                .3
            );
            assertThat(demand.configVersion()).isOne();
            UUID replica = UUID.randomUUID();
            sql.sql(
                            "INSERT INTO object_representation VALUES"
                                + " (?,?,'A','physical','NONE',10,'checksum','READY')")
                    .params(
                        replica,
                        revision
                    )
                    .update();
            var routes = new io.geostore.control.adapter.persistence.CatalogRoutes(sql);
            var jdbcReplicaLosses = new JdbcReplicaLosses(
                sql,
                routes,
                new CatalogOutbox(
                    sql,
                    mapper
                ),
                signals
            );
            var reportReplicaLossUseCase = new ReportReplicaLossUseCase(jdbcReplicaLosses);
            var browser = new ReadObservations.Event(
                    revision,
                    new UUID(0L, 0L),
                    UUID.randomUUID(),
                    "SERVED",
                    ended.minusSeconds(10),
                    "A"
            );
            var browserBatch = new ReadObservations.Batch(
                    start,
                    ended,
                    List.of(browser)
            );
            demand.ingest("B", browserBatch);
            demand.ingest("B", browserBatch);
            assertThat(demand.reads(revision, start, ended)).containsExactlyEntriesOf(Map.of("A", 2L));
            var evidence =
                    new ReplicaLosses.Evidence(
                        revision,
                        "physical",
                        "MISSING_KEY",
                        ended.minusSeconds(15),
                        ended
                    );
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    transactions.executeWithoutResult(
                                            st -> reportReplicaLossUseCase.execute(
                                                "B",
                                                replica,
                                                evidence
                                            )))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThat(routes.read(
                bucket,
                "key",
                null
            ).replicas()).hasSize(1);
            transactions.executeWithoutResult(st -> reportReplicaLossUseCase.execute(
                "A",
                replica,
                evidence
            ));
            transactions.executeWithoutResult(st -> reportReplicaLossUseCase.execute(
                "A",
                replica,
                evidence
            ));
            var after = routes.read(
                bucket,
                "key",
                null
            );
            assertThat(after.revisionId()).isEqualTo(revision);
            assertThat(after.deleted()).isFalse();
            assertThat(after.replicas()).isEmpty();
            assertThat(after.catalogRevision()).isEqualTo(2);
            var missing =
                    transactions.execute(st -> catalog.pending()).stream()
                            .filter(
                                    e ->
                                            e.signalId()
                                                    .equals(
                                                            EvaluationSignals.id(
                                                                    "LOSS/" + replica)))
                            .findFirst()
                            .orElseThrow();
            assertThat(missing.signal().path("events").toString()).contains("MISSING_REPLICA");
            assertThat(
                            sql.sql("SELECT count(*) FROM replica_loss_evidence")
                                    .query(Integer.class)
                                    .single())
                    .isOne();

        } finally {
            admin.sql("DROP SCHEMA " + schema + " CASCADE").update();
        }
    }
}
