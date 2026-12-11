package io.geostore.region.adapter.scheduling;

import io.geostore.region.adapter.control.ControlClient;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Component
public class ReadTelemetry {
    private static final Logger LOG = LoggerFactory.getLogger(ReadTelemetry.class);
    private final JdbcClient jdbcClient;
    private final ControlClient controlClient;
    private final TransactionTemplate transactionTemplate;

    public ReadTelemetry(
        JdbcClient jdbcClient,
        ControlClient controlClient,
        TransactionTemplate transactionTemplate
    ) {
        this.jdbcClient = jdbcClient;
        this.controlClient = controlClient;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * A local request never waits for telemetry HTTP. Both regional service replicas use this
     * journal.
     */
    @Transactional
    public void observe(
        UUID revisionId,
        UUID subjectId,
        UUID readId,
        boolean origin,
        boolean served
    ) {
        if (readId == null || (!origin && !served)) return;
        // Serialize timestamp assignment with the watermark boundary, not with network I/O.
        lock();
        jdbcClient
                .sql(
                        """
                        INSERT INTO read_telemetry(revision_id,subject_id,read_id,kind,observed_at)
                        SELECT ?,?,?,kind,clock_timestamp() FROM (VALUES ('ORIGIN',?),('SERVED',?)) AS facts(kind,include)
                        WHERE include ON CONFLICT DO NOTHING
                        """)
                .params(
                    revisionId,
                    subjectId,
                    readId,
                    origin,
                    served
                )
                .update();
    }

    @Transactional
    public void observeBrowser(
            UUID revisionId,
            UUID logicalReadId,
            String originRegion
    ) {
        lock();
        jdbcClient.sql("""
                INSERT INTO read_telemetry(revision_id,subject_id,read_id,kind,observed_at,origin_region)
                VALUES (?,'00000000-0000-0000-0000-000000000000',?,'SERVED',clock_timestamp(),?)
                ON CONFLICT DO NOTHING
                """).params(
                        revisionId,
                        logicalReadId,
                        originRegion
                ).update();
    }

    @Scheduled(fixedDelayString = "${telemetry.delivery-ms:5000}")
    public void deliver() {
        try {
            Batch batch = transactionTemplate.execute(status -> batch());
            controlClient
                    .api()
                    .post()
                    .uri("/internal/v1/demand/batches")
                    .body(batch)
                    .retrieve()
                    .toBodilessEntity();
            transactionTemplate.executeWithoutResult(
                    status -> {
                        for (Event event : batch.events) {
                            jdbcClient
                                    .sql(
                                            "UPDATE read_telemetry SET sent=true WHERE"
                                                    + " sequence_id=? AND NOT sent")
                                    .param(event.sequenceId)
                                    .update();
                        }
                        jdbcClient
                                .sql(
                                        "UPDATE read_telemetry_clock SET"
                                                + " covered_until=greatest(covered_until,?) WHERE"
                                                + " singleton")
                                .param(
                                        OffsetDateTime.ofInstant(
                                            batch.until,
                                            java.time.ZoneOffset.UTC
                                        ))
                                .update();
                        // Deduplication horizon for repeated SDK requests; the center also
                        // deduplicates replays.
                        jdbcClient
                                .sql(
                                        "DELETE FROM read_telemetry WHERE sent AND"
                                                + " observed_at<now()-interval '7 days'")
                                .update();
                    });
        } catch (RuntimeException failure) {
            LOG.warn(
                "Regional telemetry delivery pending ({})",
                failure.getClass().getSimpleName()
            );
        }
    }

    private void lock() {
        jdbcClient
                .sql("SELECT singleton FROM read_telemetry_clock WHERE singleton FOR UPDATE")
                .query(Boolean.class)
                .single();
    }

    private Batch batch() {
        lock();
        var times =
                jdbcClient
                        .sql(
                                "SELECT started_at,clock_timestamp() now FROM read_telemetry_clock"
                                        + " WHERE singleton")
                        .query(
                                (rs, n) ->
                                        List.of(
                                            rs.getTimestamp("started_at").toInstant(),
                                            rs.getTimestamp("now").toInstant()
                                        ))
                        .single();
        var pending =
                jdbcClient
                        .sql(
                                """
                                SELECT sequence_id,revision_id,subject_id,read_id,kind,observed_at,origin_region
                                FROM read_telemetry WHERE NOT sent ORDER BY sequence_id LIMIT 257
                                """)
                        .query(
                                (rs, n) ->
                                        new Event(
                                            rs.getLong(1),
                                            rs.getObject(
                                                2,
                                                UUID.class
                                            ),
                                            rs.getObject(
                                                3,
                                                UUID.class
                                            ),
                                            rs.getObject(
                                                4,
                                                UUID.class
                                            ),
                                            rs.getString(5),
                                            rs.getTimestamp(6).toInstant(),
                                            rs.getString(7)
                                        ))
                        .list();
        Instant until = pending.size() == 257 ? pending.get(256).observedAt : times.get(1);
        return new Batch(
            times.getFirst(),
            until,
            pending.stream().limit(256).toList()
        );
    }

    private record Event(
            long sequenceId,
            UUID revisionId,
            UUID subjectId,
            UUID readId,
            String kind,
            Instant observedAt,
            String originRegion) {}

    private record Batch(Instant since, Instant until, List<Event> events) {}
}
