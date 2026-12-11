package io.geostore.control.adapter.scheduling;

import io.geostore.control.adapter.persistence.CatalogOutbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class EvaluationJobRegistrar {
    private final JdbcClient jdbcClient;
    private final CatalogOutbox catalogOutbox;

    public EvaluationJobRegistrar(
        JdbcClient jdbcClient,
        CatalogOutbox catalogOutbox
    ) {
        this.jdbcClient = jdbcClient;
        this.catalogOutbox = catalogOutbox;
    }

    @Transactional
    public boolean register(
        UUID jobId,
        UUID revisionId,
        long configVersion,
        Collection<String> causes
    ) {
        if (causes.isEmpty()) throw new IllegalArgumentException("Missing job cause");
        var current =
                jdbcClient
                        .sql(
                                """
                                SELECT h.bucket_id,h.object_key,h.storage_class_id,v.version
                                FROM object_head h JOIN storage_class_version v ON v.class_id=h.storage_class_id AND v.is_current
                                WHERE h.current_revision_id=? FOR UPDATE OF h
                                """)
                        .param(revisionId)
                        .query(
                                (rs, n) ->
                                        new Head(
                                            rs.getObject(
                                                1,
                                                UUID.class
                                            ),
                                            rs.getString(2),
                                            rs.getObject(
                                                3,
                                                UUID.class
                                            ),
                                            rs.getLong(4)
                                        ))
                        .optional();
        if (current.isEmpty()) return false;
        Head head = current.orElseThrow();
        List<String> sorted = causes.stream().distinct().sorted().toList();
        int inserted =
                jdbcClient
                        .sql(
                                """
                                INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,cause,state,requested_at)
                                VALUES (?,?,?,?,?,?,'QUEUED',now()) ON CONFLICT(job_id) DO NOTHING
                                """)
                        .params(
                            jobId,
                            revisionId,
                            head.classId,
                            head.classVersion,
                            configVersion,
                            String.join(
                                ",",
                                sorted
                            )
                        )
                        .update();
        if (inserted != 0) {
            catalogOutbox.enqueue(
                "model.jobs",
                jobId.toString(),
                Map.of(
                    "jobId",
                    jobId,
                    "revisionId",
                    revisionId,
                    "bucketId",
                    head.bucket,
                    "key",
                    head.key,
                    "configVersion",
                    configVersion,
                    "causes",
                    sorted
                )
            );
        }
        return true;
    }

    private record Head(UUID bucket, String key, UUID classId, long classVersion) {}
}
