package io.geostore.control.adapter.scheduling;

import io.geostore.control.application.boundary.UndeliveredEvaluations;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Duration;

@Repository
public class JdbcUndeliveredEvaluations implements UndeliveredEvaluations {
    private final JdbcClient jdbcClient;

    public JdbcUndeliveredEvaluations(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void requeue(Duration quietPeriod) {
        jdbcClient.sql("""
                WITH overdue AS (
                    SELECT j.job_id,j.revision_id,j.config_version,j.cause,r.bucket_id,r.object_key
                    FROM evaluation_job j
                    JOIN object_revision r ON r.id=j.revision_id
                    LEFT JOIN outbox o ON o.destination='model.jobs' AND o.partition_key=j.job_id::text
                    WHERE j.state IN ('QUEUED','RUNNING')
                      AND j.requested_at <= now() - :delay * interval '1 millisecond'
                      AND (o.id IS NULL OR o.published_at <= now() - :delay * interval '1 millisecond')
                    ORDER BY COALESCE(o.published_at,j.requested_at), j.job_id
                    LIMIT 64 FOR UPDATE OF j SKIP LOCKED
                )
                INSERT INTO outbox(id,destination,partition_key,payload,created_at)
                SELECT gen_random_uuid(),'model.jobs',job_id::text,
                       json_build_object('jobId',job_id,'revisionId',revision_id,'configVersion',config_version,
                                         'bucketId',bucket_id,'key',object_key,'cause',cause,
                                         'causes',string_to_array(cause,','))::text,now()
                FROM overdue
                ON CONFLICT(partition_key) WHERE destination='model.jobs'
                DO UPDATE SET published_at=NULL, created_at=excluded.created_at
                WHERE outbox.published_at <= now() - :delay * interval '1 millisecond'
                """)
                .param(
                        "delay",
                        quietPeriod.toMillis()
                ).update();
    }
}
