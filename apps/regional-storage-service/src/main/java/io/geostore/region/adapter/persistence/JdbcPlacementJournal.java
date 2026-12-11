package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.PlacementJournal;
import io.geostore.region.domain.model.PlacementAttempt;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcPlacementJournal implements PlacementJournal {
    private final JdbcClient jdbcClient;

    public JdbcPlacementJournal(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void verified(
        PlacementAttempt attempt,
        long encodedLength,
        String encodedChecksum
    ) {
        // The ID and physical key are unique to this fenced attempt.
        jdbcClient
                .sql(
                        """
                        INSERT INTO local_representation
                            (id, physical_key, state, source_size, checksum, step_id, attempt_no, encoded_length, encoded_checksum)
                        VALUES (?, ?, 'PLACED', ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (id) DO NOTHING
                        """)
                .params(
                    attempt.representationId(),
                    attempt.physicalKey(),
                    attempt.sourceSize(),
                    attempt.checksum(),
                    attempt.stepId(),
                    attempt.attemptNo(),
                    encodedLength,
                    encodedChecksum
                )
                .update();
    }

    @Override
    @Transactional
    public boolean closeAndCheckUnused(PlacementAttempt attempt) {
        jdbcClient
                .sql(
                        """
                        UPDATE local_representation SET state='RETIRED'
                        WHERE id=? AND physical_key=? AND state IN ('PLACED','VERIFIED','REGISTERED','RECOVERING','RETIRED')
                        """)
                .params(
                    attempt.representationId(),
                    attempt.physicalKey()
                )
                .update();
        return jdbcClient
                .sql(
                        """
                        SELECT EXISTS(SELECT 1 FROM local_representation WHERE id=? AND physical_key=?
                            AND state IN ('RETIRED','REMOVED'))
                            AND NOT EXISTS(SELECT 1 FROM active_read WHERE representation_id=?)
                        """)
                .params(
                    attempt.representationId(),
                    attempt.physicalKey(),
                    attempt.representationId()
                )
                .query(Boolean.class)
                .single();
    }

    @Override
    public void removed(PlacementAttempt attempt) {
        jdbcClient
                .sql(
                        "UPDATE local_representation SET state='REMOVED' WHERE id=? AND"
                            + " state='RETIRED'")
                .param(attempt.representationId())
                .update();
    }
}
