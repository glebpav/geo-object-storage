package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.BarrierAcknowledgements;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public class OperationBarriers implements BarrierAcknowledgements {
    private final JdbcClient jdbcClient;

    public OperationBarriers(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public void open(
        UUID operation,
        long revision
    ) {
        jdbcClient.sql("SELECT pg_advisory_xact_lock(4270051401)").query((row, i) -> 1).single();
        jdbcClient
                .sql("INSERT INTO operation_barrier VALUES (?,?)")
                .params(
                    operation,
                    revision
                )
                .update();
        jdbcClient
                .sql(
                        "INSERT INTO barrier_region SELECT ?,id,NULL FROM region WHERE"
                            + " state='SERVING'")
                .param(operation)
                .update();
        jdbcClient
                .sql("UPDATE catalog_operation SET status='PENDING' WHERE id=?")
                .param(operation)
                .update();
        finish(operation);
    }

    @Transactional
    public void acknowledge(
        UUID operation,
        String region,
        long revision
    ) {
        var expected =
                jdbcClient
                        .sql("SELECT revision FROM operation_barrier WHERE id=? FOR UPDATE")
                        .param(operation)
                        .query(Long.class)
                        .optional();
        if (expected.isEmpty() || revision != expected.get()) {
            throw new IllegalArgumentException("Unknown barrier revision");
        }
        int changed =
                jdbcClient
                        .sql(
                                """
                                UPDATE barrier_region SET acknowledged_at=coalesce(acknowledged_at,now()) WHERE barrier_id=? AND region_id=?
                                """)
                        .params(
                            operation,
                            region
                        )
                        .update();
        if (changed == 0) {
            boolean joinsLater =
                    jdbcClient
                            .sql("SELECT EXISTS(SELECT 1 FROM region WHERE id=?)")
                            .param(region)
                            .query(Boolean.class)
                            .single();
            if (!joinsLater) {
                throw new AccessDeniedException("Unknown region for barrier");
            }
            return;
        }
        finish(operation);
    }

    private void finish(UUID operation) {
        jdbcClient
                .sql(
                        """
                        UPDATE catalog_operation SET status='SUCCEEDED' WHERE id=? AND status='PENDING'
                        AND NOT EXISTS (SELECT 1 FROM barrier_region WHERE barrier_id=? AND acknowledged_at IS NULL)
                        """)
                .params(
                    operation,
                    operation
                )
                .update();
    }
}
