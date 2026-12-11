package io.geostore.control.adapter.persistence;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.application.boundary.Evaluations;
import io.geostore.control.application.boundary.Placement;
import io.geostore.control.application.boundary.PolicyDemandSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class PolicySupersessionPostgresTest {
    private static final String DIGEST = "a".repeat(64);

    @Test
    void replacementFencesInFlightCopyAndItsRedeliveryWhileKeepingTheSourcePinned() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var scenario = new Scenario(fixture);
            scenario.accept(
                scenario.job(),
                "A",
                "B"
            );
            var old = scenario.claim(
                "B",
                "COPY"
            );
            scenario.accept(
                scenario.job(),
                "A",
                "C"
            );

            assertThat(scenario.states()).containsExactlyInAnyOrder(
                "SUPERSEDED",
                "ACTIVE"
            );
            assertThat(scenario.sql.sql("SELECT source_open FROM placement_attempt WHERE step_id=?")
                .param(old.stepId()).query(Boolean.class).single()).isTrue();
            assertThat(scenario.retry(old).done()).isTrue();
            assertThatThrownBy(() -> scenario.complete(old)).isInstanceOfSatisfying(
                ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT)
            );
            assertThatThrownBy(() -> scenario.placement.renew(
                scenario.worker("B"),
                old.stepId(),
                old.attemptNo()
            )).isInstanceOf(ResponseStatusException.class);
            scenario.placement.release(
                scenario.worker("B"),
                old.stepId(),
                old.attemptNo()
            );
            assertThat(scenario.sql.sql("SELECT source_open FROM placement_attempt WHERE step_id=?")
                .param(old.stepId()).query(Boolean.class).single()).isFalse();
            scenario.complete(scenario.claim(
                "C",
                "COPY"
            ));
            assertThat(scenario.ready()).containsExactly(
                "A",
                "C"
            );
        }
    }

    @Test
    void lateOlderCalculationCannotReplaceNewerAcceptedPlanEvenWithTheSameSnapshotRevision() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var scenario = new Scenario(fixture);
            var earlier = scenario.job();
            var later = scenario.job();
            scenario.accept(
                later,
                "A",
                "C"
            );
            scenario.accept(
                earlier,
                "A",
                "B"
            );

            assertThat(scenario.sql.sql("SELECT state FROM evaluation_job WHERE job_id=?")
                .param(earlier.id()).query(String.class).single()).isEqualTo("STALE");
            assertThat(scenario.states()).containsExactly("ACTIVE");
            scenario.complete(scenario.claim(
                "C",
                "COPY"
            ));
            assertThat(scenario.ready()).containsExactly(
                "A",
                "C"
            );
        }
    }

    @Test
    void compatibleInFlightCopyKeepsItsAttemptAcrossRecalculationAndReplaysCompletion() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var scenario = new Scenario(fixture);
            scenario.accept(
                scenario.job(),
                "A",
                "B"
            );
            var copying = scenario.claim(
                "B",
                "COPY"
            );
            scenario.accept(
                scenario.job(),
                "A",
                "B"
            );
            assertThat(scenario.sql.sql("SELECT plan_id FROM policy_step WHERE id=?")
                .param(copying.stepId()).query(UUID.class).single()).isNotEqualTo(copying.planId());
            assertThat(scenario.sql.sql("SELECT count(*) FROM policy_step").query(Integer.class).single()).isOne();
            scenario.complete(copying);
            scenario.accept(
                scenario.job(),
                "A",
                "C"
            );
            scenario.complete(copying);
            assertThat(scenario.ready()).containsExactly(
                "A",
                "B"
            );
        }
    }

    @Test
    void admittedRetirementMayFinishAfterTheNewPlanCreatesAnotherPhysicalCopyInTheSameRegion() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var scenario = new Scenario(fixture);
            scenario.addCopy("B");
            scenario.addCopy("C");
            scenario.accept(
                scenario.job(),
                "A",
                "B"
            );
            var retiring = scenario.claim(
                "C",
                "RETIRE"
            );
            assertThat(scenario.ready()).containsExactly(
                "A",
                "B"
            );
            scenario.accept(
                scenario.job(),
                "A",
                "C"
            );
            var replacement = scenario.claim(
                "C",
                "COPY"
            );
            scenario.complete(replacement);
            scenario.complete(retiring);
            scenario.complete(scenario.claim(
                "B",
                "RETIRE"
            ));

            assertThat(scenario.ready()).containsExactly(
                "A",
                "C"
            );
            assertThat(scenario.sql.sql("SELECT id FROM object_representation WHERE region_id='C' AND state='READY'")
                .query(UUID.class).single()).isEqualTo(replacement.representationId());
            assertThat(scenario.sql.sql("SELECT state FROM object_representation WHERE id=?")
                .param(retiring.representationId()).query(String.class).single()).isEqualTo("REMOVED");
        }
    }

    @Test
    void upgradeFencesUnfinishedLegacyStepsAndOrdersLaterJobsAfterTheBackfill() throws Exception {
        try (var fixture = new ControlPostgresFixture(
            "001-region",
            "002-access",
            "003-publication",
            "006-policy",
            "007-placement"
        )) {
            var scenario = new Scenario(fixture);
            for (String destination : List.of(
                "B",
                "C"
            )) {
                var job = scenario.register();
                var plan = scenario.sql.sql("""
                        INSERT INTO policy_plan VALUES (gen_random_uuid(),?,?,'[]','UNKNOWN','legacy',0,0,'ACTIVE')
                        RETURNING id
                        """).params(
                            job,
                            scenario.revision
                        ).query(UUID.class).single();
                scenario.sql.sql("""
                        INSERT INTO policy_step(id,plan_id,kind,target_region,source_representation_id,target_profile,state)
                        VALUES (gen_random_uuid(),?,'COPY',?,?,'NONE','READY')
                        """).params(
                            plan,
                            destination,
                            scenario.source
                        ).update();
            }
            fixture.migrate("db.changelog-master");
            assertThat(scenario.states()).containsExactlyInAnyOrder(
                "ACTIVE",
                "SUPERSEDED"
            );
            assertThat(scenario.sql.sql("SELECT state FROM policy_step WHERE target_region='B'").query(String.class).single())
                .isEqualTo("CANCELLED");
            scenario.accept(
                scenario.job(),
                "A",
                "C"
            );
            scenario.complete(scenario.claim(
                "C",
                "COPY"
            ));
            assertThat(scenario.ready()).containsExactly(
                "A",
                "C"
            );
        }
    }

    @Test
    void upgradeReevaluatesExcessAlreadyPublishedByConflictingLegacyPlans() throws Exception {
        try (var fixture = new ControlPostgresFixture(
            "001-region",
            "002-access",
            "003-publication",
            "006-policy",
            "007-placement"
        )) {
            var scenario = new Scenario(fixture);
            scenario.addCopy("B");
            scenario.addCopy("C");
            for (String destination : List.of(
                "B",
                "C"
            )) {
                var job = scenario.register();
                scenario.sql.sql("""
                        INSERT INTO policy_plan
                        VALUES (gen_random_uuid(),?,?,
                          jsonb_build_array(jsonb_build_object('region','A','profile','NONE'),
                                            jsonb_build_object('region',?::text,'profile','NONE')),
                          'UNKNOWN','legacy',0,0,'DONE')
                        """).params(
                            job,
                            scenario.revision,
                            destination
                        ).update();
            }
            fixture.migrate("db.changelog-master");
            UUID repair = scenario.sql.sql("""
                    SELECT j.job_id FROM evaluation_job j JOIN outbox o ON o.partition_key=j.job_id::text
                    WHERE j.cause='PLAN_RECONCILIATION' AND j.state='QUEUED' AND o.destination='model.jobs'
                    """).query(UUID.class).single();
            var snapshot = fixture.transactionTemplate.execute(status -> scenario.evaluations.snapshot(repair));
            scenario.accept(
                new Job(
                    repair,
                    snapshot.snapshotId()
                ),
                "A",
                "C"
            );
            scenario.complete(scenario.claim(
                "B",
                "RETIRE"
            ));
            assertThat(scenario.ready()).containsExactly(
                "A",
                "C"
            );
        }
    }

    private record Job(UUID id, UUID snapshot) {}

    private static class Scenario {
        private final JdbcClient sql;
        private final TransactionTemplate transactionTemplate;
        private final PostgresEvaluations evaluations;
        private final PostgresPlacement placement;
        private final UUID revision;
        private final UUID source;
        private final UUID instance = UUID.randomUUID();
        private final UUID run = UUID.randomUUID();

        Scenario(ControlPostgresFixture fixture) {
            sql = fixture.jdbcClient;
            transactionTemplate = fixture.transactionTemplate;
            var mapper = new ObjectMapper();
            var outbox = new CatalogOutbox(
                sql,
                mapper
            );
            var steps = new PolicySteps(
                sql,
                outbox
            );
            var inputs = new PolicyInputs(
                sql,
                new DefaultListableBeanFactory().getBeanProvider(PolicyDemandSource.class)
            );
            evaluations = new PostgresEvaluations(
                sql,
                inputs,
                steps,
                mapper
            );
            placement = new PostgresPlacement(
                sql,
                new CatalogRoutes(sql),
                outbox,
                steps
            );

            sql.sql("""
                    INSERT INTO region VALUES ('A','https://a.invalid','SERVING',1),('B','https://b.invalid','SERVING',1),
                                              ('C','https://c.invalid','SERVING',1)
                    """).update();
            sql.sql("UPDATE storage_class_version SET min_replicas=2,max_replicas=2,allowed_regions='A,B,C'").update();
            var bucket = sql.sql("""
                    INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision)
                    VALUES (gen_random_uuid(),'bucket',gen_random_uuid(),gen_random_uuid(),now(),1) RETURNING id
                    """).query(UUID.class).single();
            sql.sql("INSERT INTO object_head SELECT ?,'key',NULL,1,class_id FROM storage_class WHERE name='Standard'")
                .param(bucket).update();
            revision = sql.sql("""
                    INSERT INTO object_revision VALUES (gen_random_uuid(),?,'key',10,'text/plain',?,now()) RETURNING id
                    """).params(
                        bucket,
                        DIGEST
                    ).query(UUID.class).single();
            sql.sql("UPDATE object_head SET current_revision_id=?").param(revision).update();
            source = addCopy("A");
        }

        UUID addCopy(String region) {
            return sql.sql("""
                    INSERT INTO object_representation VALUES (gen_random_uuid(),?,?,'physical','NONE',10,?,'READY') RETURNING id
                    """).params(
                        revision,
                        region,
                        DIGEST
                    ).query(UUID.class).single();
        }

        UUID register() {
            return sql.sql("""
                    INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,cause,state,requested_at)
                    SELECT gen_random_uuid(),?,class_id,1,1,'MANUAL','QUEUED',now() FROM storage_class WHERE name='Standard'
                    RETURNING job_id
                    """).param(revision).query(UUID.class).single();
        }

        Job job() {
            var job = register();
            var snapshot = transactionTemplate.execute(status -> evaluations.snapshot(job));
            return new Job(
                job,
                snapshot.snapshotId()
            );
        }

        void accept(
            Job job,
            String... regions
        ) {
            var targets = Arrays.stream(regions).map(region -> new Evaluations.Target(
                region,
                "NONE",
                source
            )).toList();
            transactionTemplate.executeWithoutResult(status -> evaluations.accept(
                job.id(),
                new Evaluations.Result(
                    job.snapshot(),
                    targets,
                    0,
                    "UNKNOWN",
                    0d,
                    "test policy"
                )
            ));
        }

        Placement.Worker worker(String target) {
            return new Placement.Worker(
                target,
                instance,
                run
            );
        }

        Placement.Attempt claim(
            String region,
            String kind
        ) {
            UUID step = sql.sql("SELECT id FROM policy_step WHERE target_region=? AND kind=? AND state='READY'")
                .params(
                    region,
                    kind
                ).query(UUID.class).single();
            return transactionTemplate.execute(status -> placement.claim(
                worker(region),
                step
            ));
        }

        Placement.Attempt retry(Placement.Attempt attempt) {
            return transactionTemplate.execute(status -> placement.claim(
                worker(attempt.targetRegion()),
                attempt.stepId()
            ));
        }

        void complete(Placement.Attempt attempt) {
            var result = new Placement.Result(
                attempt.attemptNo(),
                attempt.representationId(),
                attempt.physicalKey(),
                10,
                DIGEST,
                "NONE",
                DIGEST,
                true,
                true
            );
            transactionTemplate.executeWithoutResult(status -> placement.complete(
                worker(attempt.targetRegion()),
                attempt.stepId(),
                result
            ));
        }

        List<String> ready() {
            return sql.sql("SELECT region_id FROM object_representation WHERE state='READY' ORDER BY region_id").query(String.class).list();
        }

        List<String> states() {
            return sql.sql("SELECT state FROM policy_plan").query(String.class).list();
        }
    }
}
