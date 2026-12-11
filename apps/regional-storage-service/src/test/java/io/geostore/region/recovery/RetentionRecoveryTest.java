package io.geostore.region.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import io.geostore.region.adapter.control.ControlClient;
import io.geostore.region.adapter.persistence.RegionalPermissionsProjection;
import io.geostore.region.adapter.recovery.RecoveryRunner;
import io.geostore.region.adapter.recovery.RegionalGate;
import io.geostore.region.adapter.scheduling.ReplicaAuditor;
import io.geostore.region.adapter.scheduling.S3ReplicaVerifier;
import io.geostore.region.application.boundary.ReadCatalog;

import liquibase.integration.spring.SpringLiquibase;

import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Testcontainers
class RetentionRecoveryTest {
    @Container
    static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    static final KafkaContainer KAFKA =
            new KafkaContainer("apache/kafka:4.3.1")
                    .withEnv(
                        "KAFKA_LOG_RETENTION_CHECK_INTERVAL_MS",
                        "200"
                    )
                    .withEnv(
                        "KAFKA_HEAP_OPTS",
                        "-Xms128m -Xmx256m"
                    );

    @Test
    void expiredPermissionsRequireSnapshotBeforeServing() throws Exception {
        var dataSource =
                new DriverManagerDataSource(
                    DATABASE.getJdbcUrl(),
                    DATABASE.getUsername(),
                    DATABASE.getPassword()
                );
        var migrations = new SpringLiquibase();
        migrations.setDataSource(dataSource);
        migrations.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
        migrations.afterPropertiesSet();
        var jdbc = JdbcClient.create(dataSource);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var gate =
                new RegionalGate(
                    jdbc,
                    mock(ReadCatalog.class),
                    new RegionalPermissionsProjection(jdbc),
                    mock(S3ReplicaVerifier.class),
                    mock(ReplicaAuditor.class),
                    "C"
                );
        var bucket = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var stale = UUID.randomUUID();
        var replacement = UUID.randomUUID();
        jdbc.sql(
                        "INSERT INTO region_gate(region_id,state,membership_revision,generation)"
                            + " VALUES ('C','SERVING',1,?)")
                .param(stale)
                .update();
        jdbc.sql("INSERT INTO bucket_acl(bucket_id,applied_revision) VALUES (?,1)")
                .param(bucket)
                .update();
        jdbc.sql("INSERT INTO bucket_grant VALUES (?,?,'READER')").params(
            bucket,
            actor
        ).update();
        jdbc.sql(
                        "INSERT INTO catalog_offset VALUES"
                            + " ('bucket.permissions',0,0),('catalog.events',0,0)")
                .update();

        var client = RestClient.builder().baseUrl("https://authority.test");
        var authority = MockRestServiceServer.bindTo(client).build();
        var control = mock(ControlClient.class);
        when(control.api()).thenReturn(client.build());
        String snapshot =
                """
                {"generation":"%s","buckets":[{"bucketId":"%s","revision":2,"grants":[],"generations":[{"subjectId":"%s","generation":1}],"readMode":"PRIVATE"}],"objects":[]}
                """
                        .formatted(
                            replacement,
                            bucket,
                            actor
                        );
        authority
                .expect(requestTo("https://authority.test/internal/v1/recovery/snapshot"))
                .andRespond(withSuccess(
                    snapshot,
                    MediaType.APPLICATION_JSON
                ));
        authority
                .expect(requestTo("https://authority.test/internal/v1/recovery/admission"))
                .andExpect(jsonPath("$.generation").value(replacement.toString()))
                .andExpect(jsonPath("$.manifest").isNotEmpty())
                .andRespond(
                        withSuccess(
                            "{\"admitted\":true,\"membershipRevision\":2}",
                            MediaType.APPLICATION_JSON
                        ));
        try (var admin = Admin.create(Map.of(
            "bootstrap.servers",
            KAFKA.getBootstrapServers()
        ));
                var runner = new RecoveryRunner(
                    gate,
                    control,
                    KAFKA.getBootstrapServers()
                )) {
            var partition = new TopicPartition(
                "bucket.permissions",
                0
            );
            admin.createTopics(
                            List.of(
                                new NewTopic(
                                    "catalog.events",
                                    1,
                                    (short) 1
                                ),
                                new NewTopic(
                                    partition.topic(),
                                    1,
                                    (short) 1
                                )
                                            .configs(
                                                    Map.of(
                                                        "retention.ms",
                                                        "1000",
                                                        "segment.ms",
                                                        "1"
                                                    ))
                            ))
                    .all()
                    .get(
                        15,
                        TimeUnit.SECONDS
                    );
            try (var producer =
                    new KafkaProducer<>(
                        Map.of(
                            "bootstrap.servers",
                            KAFKA.getBootstrapServers(),
                            "batch.size",
                            0
                        ),
                        new StringSerializer(),
                        new StringSerializer()
                    )) {
                for (int i = 0; i < 8; i++) {
                    Thread.sleep(50);
                    producer.send(
                                    new ProducerRecord<>(
                                        partition.topic(),
                                        0,
                                        bucket.toString(),
                                        "x".repeat(650)
                                    ))
                            .get(
                                10,
                                TimeUnit.SECONDS
                            );
                }
            }
            await().atMost(Duration.ofSeconds(30))
                    .until(
                            () ->
                                    admin.listOffsets(Map.of(
                                        partition,
                                        OffsetSpec.earliest()
                                    ))
                                                    .all()
                                                    .get()
                                                    .get(partition)
                                                    .offset()
                                            > 0);
            recover(
                transaction,
                runner
            );
            assertThat(gate.status().state()).isEqualTo("CLOSED");
            assertThat(gate.serving()).isFalse();
            recover(
                transaction,
                runner
            );
            assertThat(gate.status().state()).isEqualTo("CATCHING_UP");
            assertThat(gate.serving()).isFalse();
            assertThat(gate.status().generation()).isEqualTo(replacement);
            assertThat(
                            jdbc.sql("SELECT count(*) FROM bucket_grant WHERE subject_id=?")
                                    .param(actor)
                                    .query(Integer.class)
                                    .single())
                    .isZero();
            assertThat(gate.offsets())
                    .contains(new RegionalGate.Offset(
                        "bucket.permissions",
                        0,
                        8L
                    ));
            recover(
                transaction,
                runner
            );
            assertThat(gate.serving()).isTrue();
            authority.verify();
        }
    }

    private static void recover(
        TransactionTemplate template,
        RecoveryRunner runner
    ) {
        template.executeWithoutResult(
                transaction -> {
                    try {
                        runner.recover();
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    }
                });
    }
}
