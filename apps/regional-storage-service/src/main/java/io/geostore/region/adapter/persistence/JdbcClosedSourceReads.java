package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.ClosedSourceReads;
import io.geostore.region.domain.model.PlacementAttempt;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Repository
public class JdbcClosedSourceReads implements ClosedSourceReads {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final String instanceId;

    public JdbcClosedSourceReads(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        @Value("${INSTANCE_ID}") String instanceId
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.instanceId = instanceId;
    }

    public void record(PlacementAttempt attempt) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO closed_source_read(step_id,attempt_no,instance_id,attempt) VALUES (?,?,?,?::jsonb)
                        ON CONFLICT DO NOTHING
                        """)
                .params(
                    attempt.stepId(),
                    attempt.attemptNo(),
                    instanceId,
                    objectMapper.writeValueAsString(attempt)
                )
                .update();
    }

    public void delivered(PlacementAttempt attempt) {
        jdbcClient
                .sql("DELETE FROM closed_source_read WHERE step_id=? AND attempt_no=?")
                .params(
                    attempt.stepId(),
                    attempt.attemptNo()
                )
                .update();
    }

    public List<PlacementAttempt> pending() {
        return jdbcClient
                .sql(
                        "SELECT attempt::text FROM closed_source_read WHERE instance_id=? ORDER BY"
                            + " step_id LIMIT 64")
                .param(instanceId)
                .query(String.class)
                .list()
                .stream()
                .map(value -> objectMapper.readValue(
                    value,
                    PlacementAttempt.class
                ))
                .toList();
    }
}
