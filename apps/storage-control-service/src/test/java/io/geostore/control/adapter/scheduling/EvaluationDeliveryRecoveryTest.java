package io.geostore.control.adapter.scheduling;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.application.usecase.recovery.RecoverEvaluationDeliveriesUseCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class EvaluationDeliveryRecoveryTest {
    @Test
    void recoversMissingAndExpiredDeliveriesWithoutDuplicatingFinishedOrPendingWork() throws Exception {
        try (var database = new ControlPostgresFixture()) {
            var sql = database.jdbcClient;
            UUID revision = createRevision(sql);
            UUID missing = job(
                    sql,
                    revision,
                    "QUEUED"
            );
            UUID expired = job(
                    sql,
                    revision,
                    "RUNNING"
            );
            UUID finished = job(
                    sql,
                    revision,
                    "ACCEPTED"
            );
            sql.sql("""
                    INSERT INTO outbox(id,destination,partition_key,payload,created_at,published_at)
                    VALUES (gen_random_uuid(),'model.jobs',?,'original payload',now(),now()-interval '1 day')
                    """).param(expired.toString()).update();
            var recovery = new RecoverEvaluationDeliveriesUseCase(new JdbcUndeliveredEvaluations(sql));
            Runnable scan = () -> recovery.execute(Duration.ofMinutes(5));
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(scan);
                var second = pool.submit(scan);
                first.get();
                second.get();
            }
            scan.run();
            assertThat(sql.sql("SELECT partition_key FROM outbox WHERE published_at IS NULL")
                    .query(String.class).list()).containsExactlyInAnyOrder(
                            missing.toString(),
                            expired.toString()
                    );
            assertThat(sql.sql("SELECT payload::jsonb->>'jobId' FROM outbox WHERE partition_key=?")
                    .param(missing.toString()).query(String.class).single()).isEqualTo(missing.toString());
            assertThat(sql.sql("SELECT payload FROM outbox WHERE partition_key=?")
                    .param(expired.toString()).query(String.class).single()).isEqualTo("original payload");
            sql.sql("UPDATE outbox SET published_at=now()").update();
            scan.run();
            assertThat(sql.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL OR partition_key=?")
                    .param(finished.toString()).query(Integer.class).single()).isZero();
        }
    }

    private static UUID createRevision(JdbcClient jdbcClient) {
        var bucket = UUID.randomUUID();
        var revision = UUID.randomUUID();
        jdbcClient.sql("""
                INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision)
                VALUES (?,'test',gen_random_uuid(),gen_random_uuid(),now(),1)
                """).param(bucket).update();
        jdbcClient.sql("""
                INSERT INTO object_head(bucket_id,object_key,catalog_revision,storage_class_id)
                SELECT ?,'key',1,class_id FROM storage_class WHERE name='Standard'
                """).param(bucket).update();
        jdbcClient.sql("""
                INSERT INTO object_revision VALUES (?,?,'key',1,'text/plain','checksum',now())
                """).params(
                        revision,
                        bucket
                ).update();
        return revision;
    }

    private static UUID job(
            JdbcClient jdbcClient,
            UUID revision,
            String state
    ) {
        var jobId = UUID.randomUUID();
        jdbcClient.sql("""
                INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,
                                           cause,state,requested_at)
                SELECT ?,?,class_id,1,1,'FIRST_PUBLICATION',?,now()-interval '1 day'
                FROM storage_class WHERE name='Standard'
                """).params(
                        jobId,
                        revision,
                        state
                ).update();
        return jobId;
    }
}
