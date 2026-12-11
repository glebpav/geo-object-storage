package io.geostore.control.adapter.scheduling;

import io.geostore.control.adapter.web.RegionIdentity;
import io.geostore.control.application.boundary.PolicyDemandSource;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
class DemandTelemetry {
    private final RegionIdentity regionIdentity;
    private final DemandRepository demandRepository;

    DemandTelemetry(
        RegionIdentity regionIdentity,
        DemandRepository demandRepository
    ) {
        this.regionIdentity = regionIdentity;
        this.demandRepository = demandRepository;
    }

    record Event(
            UUID revisionId,
            UUID subjectId,
            UUID readId,
            String kind,
            Instant observedAt,
            String originRegion
    ) {}

    record Batch(Instant since, Instant until, List<Event> events) {}

    @PostMapping("/internal/v1/demand/batches")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void ingest(
        @AuthenticationPrincipal Jwt jwt,
        @RequestBody Batch batch
    ) {
        demandRepository.ingest(
            regionIdentity.region(jwt),
            batch
        );
    }
}

@Repository
class DemandRepository implements PolicyDemandSource {
    private final JdbcClient jdbcClient;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    DemandRepository(
        JdbcClient jdbcClient,
        tools.jackson.databind.ObjectMapper objectMapper
    ) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public long configVersion() {
        return jdbcClient
                .sql("SELECT max(version) FROM scheduler_config")
                .query(Long.class)
                .single();
    }

    @Override
    public ModelConfig modelConfig(long version) {
        return jdbcClient
                .sql("SELECT model FROM scheduler_config WHERE version=?")
                .param(version)
                .query((rs, n) -> objectMapper.readValue(
                    rs.getString(1),
                    ModelConfig.class
                ))
                .single();
    }

    @Transactional
    public void ingest(
        String region,
        DemandTelemetry.Batch batch
    ) {
        if (batch.events() == null
                || batch.events().size() > 256
                || batch.since() == null
                || batch.until() == null
                || batch.until().isBefore(batch.since())
                || batch.until().isAfter(Instant.now().plusSeconds(30))) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Invalid telemetry batch"
            );
        }
        for (var event : batch.events()) {
            if (event.readId() == null
                    || event.subjectId() == null
                    || event.revisionId() == null
                    || event.observedAt() == null
                    || event.observedAt().isBefore(batch.since())
                    || event.observedAt().isAfter(batch.until())) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid telemetry event"
                );
            }
            if ("ORIGIN".equals(event.kind())) {
                jdbcClient
                        .sql(
                                """
                                INSERT INTO demand_read(subject_id,logical_read_id,revision_id,origin_region,observed_at)
                                VALUES (?,?,?,?,?) ON CONFLICT(subject_id,logical_read_id,revision_id) DO UPDATE
                                SET origin_region=coalesce(demand_read.origin_region,excluded.origin_region),
                                    observed_at=coalesce(demand_read.observed_at,excluded.observed_at)
                                """)
                        .params(
                            event.subjectId(),
                            event.readId(),
                            event.revisionId(),
                            region,
                            time(event.observedAt())
                        )
                        .update();
            } else if ("SERVED".equals(event.kind())) {
                jdbcClient
                        .sql(
                                """
                                INSERT INTO demand_read(subject_id,logical_read_id,revision_id,served_at,origin_region)
                                VALUES (?,?,?,?,(SELECT id FROM region WHERE id=?))
                                ON CONFLICT(subject_id,logical_read_id,revision_id) DO UPDATE
                                SET served_at=least(demand_read.served_at,excluded.served_at),
                                    origin_region=coalesce(demand_read.origin_region,excluded.origin_region)
                                """)
                        .params(
                            event.subjectId(),
                            event.readId(),
                            event.revisionId(),
                            time(event.observedAt()),
                            event.originRegion()
                        )
                        .update();
            } else {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unknown telemetry event"
                );
            }
        }
        jdbcClient
                .sql(
                        """
                        INSERT INTO demand_coverage(region_id,coverage_start,covered_until) VALUES (?,?,?)
                        ON CONFLICT(region_id) DO UPDATE SET coverage_start=greatest(demand_coverage.coverage_start,excluded.coverage_start),
                          covered_until=greatest(demand_coverage.covered_until,excluded.covered_until)
                        """)
                .params(
                    region,
                    time(batch.since()),
                    time(batch.until())
                )
                .update();
    }

    /** Common contiguous interval covered by every currently serving origin and data endpoint. */
    Coverage coverage() {
        return jdbcClient
                .sql(
                        """
                        SELECT CASE WHEN count(c.region_id)=count(*) THEN max(c.coverage_start) END first,
                               CASE WHEN count(c.region_id)=count(*) THEN min(c.covered_until) END last
                        FROM region r LEFT JOIN demand_coverage c ON c.region_id=r.id WHERE r.state='SERVING'
                        """)
                .query(
                        (rs, n) ->
                                new Coverage(
                                    rs.getObject(
                                        "first",
                                        OffsetDateTime.class
                                    ),
                                    rs.getObject(
                                        "last",
                                        OffsetDateTime.class
                                    )
                                ))
                .single();
    }

    record Coverage(OffsetDateTime start, OffsetDateTime end) {
        boolean contains(
            Instant first,
            Instant last
        ) {
            return start != null
                    && end != null
                    && !first.isBefore(start.toInstant())
                    && !last.isAfter(end.toInstant());
        }
    }

    Map<String, Long> reads(
        UUID revisionId,
        Instant first,
        Instant last
    ) {
        var counts = new HashMap<String, Long>();
        jdbcClient
                .sql(
                        """
                        SELECT origin_region,count(*) reads FROM demand_read
                        WHERE revision_id=? AND origin_region IS NOT NULL AND served_at>=? AND served_at<?
                        GROUP BY origin_region
                        """)
                .params(
                    revisionId,
                    time(first),
                    time(last)
                )
                .query(
                        (rs, n) -> {
                            counts.put(
                                rs.getString(1),
                                rs.getLong(2)
                            );
                            return rs.getLong(2);
                        })
                .list();
        return Map.copyOf(counts);
    }

    @Override
    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Result facts(
        UUID revisionId,
        UUID classId
    ) {
        long seconds =
                jdbcClient
                        .sql(
                                "SELECT (settings->>'windowSeconds')::bigint FROM scheduler_config"
                                        + " ORDER BY version DESC LIMIT 1")
                        .query(Long.class)
                        .single();
        var coverage = coverage();
        if (coverage.start == null
                || coverage.end == null
                || !coverage.start.isBefore(coverage.end)) {
            return new Result(
                Map.of(),
                Map.of(),
                0,
                false
            );
        }
        Instant until = coverage.end.toInstant();
        Instant start = until.minusSeconds(seconds);
        var published =
                jdbcClient
                        .sql("SELECT published_at FROM object_revision WHERE id=?")
                        .param(revisionId)
                        .query(OffsetDateTime.class)
                        .single()
                        .toInstant();
        boolean complete = coverage.contains(
            start,
            until
        ) && !published.isAfter(start);
        Map<String, Double> observed = new HashMap<>();
        if (complete)
            reads(
                revisionId,
                start,
                until
            )
                    .forEach((region, n) -> observed.put(
                        region,
                        n * 3600d / seconds
                    ));
        // Compare first fully covered age windows with the initial phase of this class, counting
        // quiet objects too.
        String cohort =
                """
                WITH cohort AS (
                    SELECT DISTINCT r.id,r.published_at FROM object_revision r JOIN evaluation_job j ON j.revision_id=r.id
                    WHERE j.class_id=? AND j.cause='FIRST_PUBLICATION' AND r.id<>?
                      AND r.published_at>=? AND r.published_at<=?::timestamptz - (? * interval '1 second'))
                """;
        Object[] parameters = {classId, revisionId, coverage.start, coverage.end, seconds};
        long objects =
                jdbcClient
                        .sql(cohort + "SELECT count(*) FROM cohort")
                        .params(parameters)
                        .query(Long.class)
                        .single();
        var history = new HashMap<String, Long>();
        jdbcClient
                .sql(
                        cohort
                                + """
                                SELECT d.origin_region,count(*) FROM cohort c JOIN demand_read d ON d.revision_id=c.id
                                WHERE d.origin_region IS NOT NULL AND d.served_at>=c.published_at
                                  AND d.served_at<c.published_at + (:age * interval '1 second') GROUP BY d.origin_region
                                """
                                        .replace(
                                            ":age",
                                            Long.toString(seconds)
                                        ))
                .params(parameters)
                .query(
                        (rs, n) -> {
                            history.put(
                                rs.getString(1),
                                rs.getLong(2)
                            );
                            return rs.getLong(2);
                        })
                .list();
        return new Result(
            Map.copyOf(observed),
            Map.copyOf(history),
            objects * (seconds / 3600d),
            complete
        );
    }

    static OffsetDateTime time(Instant value) {
        return OffsetDateTime.ofInstant(
            value,
            ZoneOffset.UTC
        );
    }
}
