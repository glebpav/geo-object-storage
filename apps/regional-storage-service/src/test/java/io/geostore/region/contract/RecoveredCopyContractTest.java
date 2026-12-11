package io.geostore.region.contract;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;

import io.geostore.region.adapter.control.ControlClient;
import io.geostore.region.adapter.persistence.JdbcReadCatalog;
import io.geostore.region.adapter.recovery.RegionalGate;
import io.geostore.region.adapter.scheduling.ReplicaAuditor;
import io.geostore.region.adapter.scheduling.S3ReplicaVerifier;
import io.geostore.region.application.boundary.PermissionsProjection;
import io.geostore.region.config.RegionalProcessRun;
import io.geostore.region.domain.model.CatalogRecord;

import liquibase.integration.spring.SpringLiquibase;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

@EnabledIfEnvironmentVariable(named = "GEO_CONTRACT_JDBC", matches = ".+")
class RecoveredCopyContractTest {
    @Test
    void authoritativeRefreshRepairsAnEmptyRouteAfterReadmission(@TempDir Path directory) throws Exception {
        var dataSource = new DriverManagerDataSource(
            System.getenv("GEO_CONTRACT_JDBC"),
            "geo_app",
            Files.readString(Path.of(System.getenv("GEO_CONTRACT_DB_PASSWORD_FILE"))).strip()
        );
        var migration = new SpringLiquibase();
        migration.setDataSource(dataSource);
        migration.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
        migration.afterPropertiesSet();
        var catalog = new JdbcReadCatalog(
            JdbcClient.create(dataSource),
            new ObjectMapper(),
            (bucketId, subjectId, action) -> {},
            "A",
            "A1",
            new RegionalProcessRun(directory.resolve("run"))
        );
        var bucket = UUID.randomUUID();
        var revision = UUID.randomUUID();
        var source = new CatalogRecord.Replica(
            "C",
            "https://c.invalid",
            UUID.randomUUID(),
            "physical-key",
            "NONE",
            5,
            "checksum"
        );
        var empty = new CatalogRecord(
            bucket,
            "key",
            revision,
            4,
            false,
            5,
            "text/plain",
            "checksum",
            List.of(),
            null
        );
        var restored = new CatalogRecord(
            bucket,
            "key",
            revision,
            4,
            false,
            5,
            "text/plain",
            "checksum",
            List.of(source),
            null
        );
        var deleted = new CatalogRecord(
            bucket,
            "key",
            null,
            5,
            true,
            0,
            null,
            null,
            List.of(),
            null
        );
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transactions.executeWithoutResult(status -> {
            status.setRollbackOnly();
            catalog.apply(empty);
            assertThat(catalog.hasEntry(
                bucket,
                "key"
            )).isFalse();
            catalog.refresh(restored);
            catalog.apply(empty);
            assertThat(catalog.admit(
                bucket,
                "key",
                UUID.randomUUID(),
                null,
                null,
                null
            ).record().replicas()).containsExactly(source);

            catalog.apply(deleted);
            catalog.refresh(restored);
            assertThat(catalog.hasEntry(
                bucket,
                "key"
            )).isFalse();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyDatabaseReplaysLossOrPromotesReturnedBytes(
        boolean bytesReturn,
        @TempDir Path directory
    ) throws Exception {
        String url = System.getenv("GEO_CONTRACT_JDBC");
        String password =
                Files.readString(Path.of(System.getenv("GEO_CONTRACT_DB_PASSWORD_FILE"))).strip();
        String schema = "recover_" + UUID.randomUUID().toString().replace(
            "-",
            ""
        );
        var setup = JdbcClient.create(new DriverManagerDataSource(
            url,
            "geo_app",
            password
        ));
        setup.sql("CREATE SCHEMA " + schema).update();
        var physicalBucket = "test-" + UUID.randomUUID();
        String key = "snapshot-object";
        try (var s3 =
                S3Client.builder()
                        .endpointOverride(URI.create(System.getenv("GEO_CONTRACT_S3")))
                        .region(Region.US_EAST_1)
                        .forcePathStyle(true)
                        .credentialsProvider(
                                StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create(
                                            "region-a",
                                            Files.readString(
                                                                Path.of(
                                                                        System.getenv(
                                                                                "GEO_CONTRACT_STORE_SECRET_FILE")))
                                                        .strip()
                                        )))
                        .build()) {
            s3.createBucket(r -> r.bucket(physicalBucket));
            try {
                var datasource =
                        new DriverManagerDataSource(
                            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                            "geo_app",
                            password
                        );
                var migration = new SpringLiquibase();
                migration.setDataSource(datasource);
                migration.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
                migration.afterPropertiesSet();
                var sql = JdbcClient.create(datasource);
                var tx = new TransactionTemplate(new DataSourceTransactionManager(datasource));
                var run = new RegionalProcessRun(directory.resolve("run"));
                var catalog =
                        new JdbcReadCatalog(
                            sql,
                            new ObjectMapper(),
                            (bucket, subject, action) -> {},
                            "A",
                            "A1",
                            run
                        );
                var verifier = new S3ReplicaVerifier(
                    s3,
                    physicalBucket
                );
                var control = mock(ControlClient.class);
                var http = RestClient.builder().baseUrl("https://control");
                var server = MockRestServiceServer.bindTo(http).build();
                when(control.api()).thenReturn(http.build());
                var auditor = new ReplicaAuditor(
                    sql,
                    verifier,
                    control,
                    tx,
                    "A1",
                    run
                );
                var gate =
                        new RegionalGate(
                            sql,
                            catalog,
                            mock(PermissionsProjection.class),
                            verifier,
                            auditor,
                            "A"
                        );
                byte[] original = "published original bytes".getBytes(StandardCharsets.UTF_8);
                String digest =
                        HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(original));
                var replica =
                        new CatalogRecord.Replica(
                            "A",
                            "https://a",
                            UUID.randomUUID(),
                            key,
                            "NONE",
                            original.length,
                            digest
                        );
                var record =
                        new CatalogRecord(
                            UUID.randomUUID(),
                            "file",
                            UUID.randomUUID(),
                            1,
                            false,
                            original.length,
                            "text/plain",
                            digest,
                            List.of(replica),
                            null
                        );
                var snapshot =
                        new RegionalGate.Snapshot(
                            UUID.randomUUID(),
                            List.of(),
                            List.of(record)
                        );
                assertThat(
                                sql.sql("SELECT count(*) FROM local_representation")
                                        .query(Integer.class)
                                        .single())
                        .isZero();
                tx.executeWithoutResult(st -> gate.install(
                    snapshot,
                    List.of()
                ));
                assertThat(state(sql)).isEqualTo("RECOVERING");
                assertThatThrownBy(
                                () ->
                                        catalog.admit(
                                            record.bucketId(),
                                            "file",
                                            UUID.randomUUID(),
                                            null,
                                            null,
                                            null
                                        ))
                        .isInstanceOfSatisfying(
                            ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(409)
                        );
                auditor.check();
                assertThat(
                                sql.sql("SELECT problem FROM replica_audit")
                                        .query(String.class)
                                        .single())
                        .isEqualTo("MISSING_KEY");
                // Move only this private schema's retry clock; both S3 checks are independent HTTP
                // calls.
                sql.sql(
                                "UPDATE replica_audit SET"
                                    + " due_at=now(),first_problem_at=now()-interval '11 seconds'")
                        .update();
                if (bytesReturn) {
                    s3.putObject(
                        r -> r.bucket(physicalBucket).key(key),
                        RequestBody.fromBytes(original)
                    );
                } else {
                    server.expect(
                                    requestTo(
                                            "https://control/internal/v1/representations/"
                                                    + replica.representationId()
                                                    + "/loss"))
                            .andExpect(method(HttpMethod.PUT))
                            .andExpect(
                                    jsonPath("$.revisionId").value(record.revisionId().toString()))
                            .andExpect(jsonPath("$.condition").value("MISSING_KEY"))
                            .andRespond(withNoContent());
                }
                auditor.check();
                server.verify();
                if (bytesReturn) {
                    assertThat(state(sql)).isEqualTo("PLACED");
                    var admission =
                            tx.execute(
                                    st ->
                                            catalog.admit(
                                                record.bucketId(),
                                                "file",
                                                UUID.randomUUID(),
                                                record.revisionId(),
                                                replica.representationId(),
                                                digest
                                            ));
                    assertThat(admission.replica()).isEqualTo(replica);
                    catalog.release(admission.readId());
                    try (var content = s3.getObject(r -> r.bucket(physicalBucket).key(key))) {
                        assertThat(content.readAllBytes()).isEqualTo(original);
                    }
                } else {
                    assertThat(state(sql)).isEqualTo("RECOVERING");
                    assertThat(
                                    sql.sql("SELECT retired FROM replica_audit")
                                            .query(Boolean.class)
                                            .single())
                            .isTrue();
                    auditor.check();
                    server.verify();
                }
            } finally {
                s3.deleteObject(r -> r.bucket(physicalBucket).key(key));
                s3.deleteBucket(r -> r.bucket(physicalBucket));
            }
        } finally {
            setup.sql("DROP SCHEMA " + schema + " CASCADE").update();
        }
    }

    private String state(JdbcClient sql) {
        return sql.sql("SELECT state FROM local_representation").query(String.class).single();
    }
}
