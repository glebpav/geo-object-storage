package io.geostore.control.adapter.persistence;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.domain.model.CatalogCommandConflict;
import io.geostore.control.domain.model.WriteReceipt;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class BucketCommandPostgresTest {
    private final UUID bucket = UUID.randomUUID();
    private final UUID admin = UUID.randomUUID();
    private final UUID subject = UUID.randomUUID();
    private ControlPostgresFixture fixture;
    private OperationBarriers operationBarriers;
    private PostgresLifecycle postgresLifecycle;
    private PostgresBucketGrants postgresBucketGrants;
    private PostgresPublications postgresPublications;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new ControlPostgresFixture();
        var jdbcClient = fixture.jdbcClient;
        var catalogRoutes = new CatalogRoutes(jdbcClient);
        var catalogCommands = new CatalogCommands(jdbcClient);
        var catalogOutbox = new CatalogOutbox(
            jdbcClient,
            new ObjectMapper()
        );
        operationBarriers = new OperationBarriers(jdbcClient);
        postgresPublications = new PostgresPublications(
            jdbcClient,
            operationBarriers,
            mock(PolicyInputs.class),
            catalogRoutes,
            catalogOutbox
        );
        postgresLifecycle = new PostgresLifecycle(
            jdbcClient,
            postgresPublications,
            catalogCommands,
            catalogRoutes,
            operationBarriers,
            catalogOutbox
        );
        postgresBucketGrants = new PostgresBucketGrants(
            jdbcClient,
            catalogCommands,
            catalogOutbox
        );
        jdbcClient.sql("""
                INSERT INTO region(id,endpoint,state,membership_revision)
                VALUES ('A','https://a.invalid','SERVING',1),('C','https://c.invalid','SERVING',1)
                """).update();
        jdbcClient.sql("""
                INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision,read_mode)
                VALUES (?,'reports',?,?,now(),1,'PUBLIC')
                """).params(
                    bucket,
                    admin,
                    UUID.randomUUID()
                ).update();
        jdbcClient.sql("INSERT INTO bucket_grant VALUES (?,?,'BUCKET_ADMIN')").params(
            bucket,
            admin
        ).update();
    }

    @AfterEach
    void tearDown() {
        if (fixture != null) fixture.close();
    }

    @Test
    void repeatedRevocationWaitsForTheSameRegionalAcknowledgements() {
        grant(
            UUID.randomUUID(),
            "READER"
        );
        assertSharedBarrier(this::revoke);
    }

    @Test
    void repeatedPrivateModeWaitsForTheSameRegionalAcknowledgements() {
        assertSharedBarrier(id -> postgresLifecycle.mode(
            admin,
            bucket,
            "PRIVATE",
            id
        ));
    }

    @Test
    void grantReplayReturnsItsOriginalRevisionAfterAConfirmedRevocation() {
        var request = UUID.randomUUID();
        long original = grant(
            request,
            "READER"
        );
        var revokeRequest = UUID.randomUUID();
        fixture.transactionTemplate.executeWithoutResult(tx -> revoke(revokeRequest));
        acknowledge(
            revokeRequest,
            "A"
        );
        acknowledge(
            revokeRequest,
            "C"
        );
        assertThat(status(revokeRequest)).isEqualTo("SUCCEEDED");
        assertThat(grant(
            request,
            "READER"
        )).isEqualTo(original);
        assertThatThrownBy(() -> grant(
            request,
            "EDITOR"
        )).isInstanceOf(CatalogCommandConflict.class);
        assertThat(fixture.jdbcClient.sql("SELECT count(*) FROM bucket_grant WHERE subject_id=?")
                .param(subject).query(Long.class).single()).isZero();
        assertThat(fixture.jdbcClient.sql("SELECT count(*) FROM outbox WHERE destination='bucket.permissions'")
                .query(Long.class).single()).isEqualTo(2);
    }

    private void assertSharedBarrier(Function<UUID, WriteReceipt> restrict) {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        fixture.transactionTemplate.executeWithoutResult(tx -> restrict.apply(first));
        acknowledge(
            first,
            "A"
        );
        var receipt = fixture.transactionTemplate.execute(tx -> restrict.apply(second));
        assertThat(receipt.status()).isEqualTo("PENDING");
        assertThat(receipt.operationId()).isEqualTo(second);
        assertThat(fixture.jdbcClient.sql("SELECT count(*) FROM operation_barrier")
                .query(Long.class).single()).isOne();
        assertThat(fixture.transactionTemplate.execute(tx -> restrict.apply(second)).status()).isEqualTo("PENDING");
        acknowledge(
            first,
            "C"
        );
        assertThat(status(first)).isEqualTo("SUCCEEDED");
        assertThat(status(second)).isEqualTo("SUCCEEDED");
        var after = fixture.transactionTemplate.execute(tx -> restrict.apply(UUID.randomUUID()));
        assertThat(after.status()).isEqualTo("SUCCEEDED");
    }

    private WriteReceipt revoke(UUID request) {
        return postgresLifecycle.revoke(
            admin,
            bucket,
            subject,
            "READER",
            request
        );
    }

    private long grant(
        UUID request,
        String role
    ) {
        return fixture.transactionTemplate.execute(tx -> postgresBucketGrants.grant(
            bucket,
            admin,
            subject,
            role,
            request
        ));
    }

    private String status(UUID request) {
        return postgresPublications.status(
            admin,
            request
        ).orElseThrow().status();
    }

    private void acknowledge(
        UUID request,
        String region
    ) {
        record Barrier(UUID id, long revision) {}
        var barrier = fixture.jdbcClient.sql("""
                SELECT b.id,b.revision FROM operation_barrier b JOIN catalog_operation o ON o.id=b.id
                WHERE o.client_operation_id=?
                """).param(request).query(Barrier.class).single();
        fixture.transactionTemplate.executeWithoutResult(tx -> operationBarriers.acknowledge(
            barrier.id(),
            region,
            barrier.revision()
        ));
    }
}
