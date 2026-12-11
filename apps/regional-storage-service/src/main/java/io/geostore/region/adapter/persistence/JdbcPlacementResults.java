package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.PlacementResults;
import io.geostore.region.config.RegionalProcessRun;
import io.geostore.region.domain.model.PlacementAttempt;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Repository
public class JdbcPlacementResults implements PlacementResults {
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final RegionalProcessRun regionalProcessRun;
    private final String instanceId;

    public JdbcPlacementResults(
        JdbcClient jdbcClient,
        ObjectMapper objectMapper,
        RegionalProcessRun regionalProcessRun,
        @Value("${INSTANCE_ID}") String instanceId
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
        this.regionalProcessRun = regionalProcessRun;
        this.instanceId = instanceId;
    }

    public void writing(PlacementAttempt attempt) {
        jdbcClient
                .sql(
                        """
                        INSERT INTO placement_result(physical_key,attempt,instance_id,run_id,state)
                        VALUES(?,?::jsonb,?,?,'WRITING') ON CONFLICT DO NOTHING
                        """)
                .params(
                    attempt.physicalKey(),
                    objectMapper.writeValueAsString(attempt),
                    instanceId,
                    regionalProcessRun.id()
                )
                .update();
    }

    public void verified(Candidate candidate) {
        int count =
                jdbcClient
                        .sql(
                                """
                                UPDATE placement_result SET state='VERIFIED',size=?,checksum=?
                                WHERE physical_key=? AND state IN ('WRITING','VERIFIED')
                                """)
                        .params(
                            candidate.size(),
                            candidate.checksum(),
                            candidate.attempt().physicalKey()
                        )
                        .update();
        if (count != 1) {
            throw new IllegalStateException("Placement candidate is no longer writable");
        }
    }

    public void clear(PlacementAttempt attempt) {
        jdbcClient
                .sql("DELETE FROM placement_result WHERE physical_key=?")
                .param(attempt.physicalKey())
                .update();
    }

    @Transactional
    public void abandon(PlacementAttempt attempt) {
        jdbcClient
                .sql("UPDATE placement_result SET state='ABANDONED' WHERE physical_key=?")
                .param(attempt.physicalKey())
                .update();
        jdbcClient
                .sql(
                        "UPDATE local_representation SET state='DISCARDED' WHERE id=? AND"
                            + " state='PLACED'")
                .param(attempt.representationId())
                .update();
    }

    public List<Candidate> pending() {
        return jdbcClient
                .sql(
                        """
                        SELECT attempt::text,size,checksum FROM placement_result
                        WHERE state='VERIFIED' AND instance_id=? ORDER BY physical_key LIMIT 64
                        """)
                .param(instanceId)
                .query(
                        (row, index) ->
                                new Candidate(
                                    objectMapper.readValue(
                                        row.getString(1),
                                        PlacementAttempt.class
                                    ),
                                    row.getLong(2),
                                    row.getString(3)
                                ))
                .list();
    }

    public List<String> abandoned() {
        return jdbcClient
                .sql("SELECT physical_key FROM placement_result WHERE state='ABANDONED' LIMIT 64")
                .query(String.class)
                .list();
    }

    public void swept(String physicalKey) {
        jdbcClient
                .sql("DELETE FROM placement_result WHERE physical_key=? AND state='ABANDONED'")
                .param(physicalKey)
                .update();
    }
}
