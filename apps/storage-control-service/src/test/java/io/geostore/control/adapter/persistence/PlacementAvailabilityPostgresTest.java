package io.geostore.control.adapter.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.application.boundary.ObjectRoutes;
import io.geostore.control.application.boundary.Placement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;

import tools.jackson.databind.ObjectMapper;

import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class PlacementAvailabilityPostgresTest {
    @Test
    void retireWaitsForMembershipAndKeepsSourceUntilDestinationCanServe() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            JdbcClient jdbcClient = fixture.jdbcClient;
            var scenario = seedTransfer(jdbcClient);
            var catalogRoutes = new CatalogRoutes(jdbcClient);
            var catalogOutbox = new CatalogOutbox(
                jdbcClient,
                new ObjectMapper()
            );
            var placement = new PostgresPlacement(
                jdbcClient,
                catalogRoutes,
                catalogOutbox,
                new PolicySteps(
                    jdbcClient,
                    catalogOutbox
                )
            );
            var worker = new Placement.Worker(
                "B",
                UUID.randomUUID(),
                UUID.randomUUID()
            );

            fixture.transactionTemplate.executeWithoutResult(recovery -> {
                jdbcClient.sql("UPDATE region SET state='RECOVERING' WHERE id='C'").update();
                var claim = CompletableFuture.runAsync(() ->
                    assertThatThrownBy(() -> fixture.transactionTemplate.execute(status -> {
                        jdbcClient.sql("SET LOCAL lock_timeout='400ms'").update();
                        return placement.claim(
                            worker,
                            scenario.stepId()
                        );
                    })).rootCause()
                        .isInstanceOfSatisfying(
                            SQLException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("55P03")
                        )
                );
                assertThat(claim).succeedsWithin(Duration.ofSeconds(10));
            });
            var deferred = fixture.transactionTemplate.execute(status -> placement.claim(
                worker,
                scenario.stepId()
            ));
            assertThat(deferred).isNull();
            assertThat(catalogRoutes.read(
                scenario.bucketId(),
                "object",
                null
            ).replicas()).extracting(ObjectRoutes.Replica::regionId).containsExactly("B");
            assertThat(jdbcClient.sql("SELECT count(*) FROM outbox WHERE destination='catalog.events'")
                    .query(Integer.class).single()).isZero();

            jdbcClient.sql("UPDATE region SET state='SERVING' WHERE id='C'").update();
            var attempt = fixture.transactionTemplate.execute(status -> placement.claim(
                worker,
                scenario.stepId()
            ));
            assertThat(attempt).isNotNull();
            assertThat(attempt.done()).isFalse();
            assertThat(catalogRoutes.read(
                scenario.bucketId(),
                "object",
                null
            ).replicas()).extracting(ObjectRoutes.Replica::regionId).containsExactly("C");
            assertThat(jdbcClient.sql("SELECT count(*) FROM outbox WHERE destination='catalog.events'")
                    .query(Integer.class).single()).isOne();
        }
    }

    private record Scenario(
            UUID bucketId,
            UUID stepId
    ) {}

    private Scenario seedTransfer(JdbcClient jdbcClient) {
        jdbcClient.sql("""
                INSERT INTO region VALUES ('B','https://b.invalid','SERVING',1),
                                          ('C','https://c.invalid','SERVING',1)
                """).update();
        UUID bucket = jdbcClient.sql("""
                INSERT INTO bucket VALUES (gen_random_uuid(),'bucket',gen_random_uuid(),gen_random_uuid(),now(),1)
                RETURNING id
                """).query(UUID.class).single();
        jdbcClient.sql("""
                INSERT INTO object_head SELECT ?,'object',NULL,1,class_id FROM storage_class WHERE name='Standard'
                """).param(bucket).update();
        UUID revision = jdbcClient.sql("""
                INSERT INTO object_revision VALUES (gen_random_uuid(),?,'object',5,'text/plain','digest',now())
                RETURNING id
                """).param(bucket).query(UUID.class).single();
        jdbcClient.sql("UPDATE object_head SET current_revision_id=?").param(revision).update();
        jdbcClient.sql("""
                INSERT INTO object_representation
                SELECT gen_random_uuid(),?,id,'key','NONE',5,'digest','READY' FROM region WHERE id IN ('B','C')
                """).param(revision).update();
        jdbcClient.sql("""
                INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,cause,state,requested_at)
                SELECT gen_random_uuid(),?,class_id,1,1,'FIRST_PUBLICATION','DONE',now()
                FROM storage_class WHERE name='Standard'
                """).param(revision).update();
        jdbcClient.sql("""
                INSERT INTO policy_plan
                SELECT gen_random_uuid(),job_id,revision_id,'[]','UNKNOWN','TRANSFER',0,0,'RUNNING' FROM evaluation_job
                WHERE revision_id=?
                """).param(revision).update();
        UUID step = jdbcClient.sql("""
                INSERT INTO policy_step(id,plan_id,kind,target_region,source_representation_id,target_profile,state)
                SELECT gen_random_uuid(),p.id,'RETIRE','B',r.id,'NONE','READY'
                FROM policy_plan p JOIN object_representation r USING (revision_id)
                WHERE r.region_id='B' AND p.revision_id=? RETURNING id
                """).param(revision).query(UUID.class).single();
        return new Scenario(
            bucket,
            step
        );
    }
}
