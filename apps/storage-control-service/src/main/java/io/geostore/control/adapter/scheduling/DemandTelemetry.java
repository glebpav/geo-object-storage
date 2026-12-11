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

import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
        UUID jobId,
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
        var observed = observedDemand(
            jobId,
            revisionId,
            coverage,
            seconds
        );
        if (coverage.start == null || coverage.end == null || !coverage.start.isBefore(coverage.end)) {
            return new Result(
                observed.orElseGet(Map::of),
                Map.of(),
                0,
                observed.isPresent()
            );
        }
        // Attribute only the covered part of each revision's early life spent in this class.
        var history = new HashMap<String, Long>();
        double objectHours = jdbcClient.sql("""
                WITH intervals AS (
                    SELECT r.id, greatest(i.started_at,r.published_at,:first) AS lo,
                           least(i.ended_at,:last,r.published_at + :seconds * interval '1 second') AS hi
                    FROM revision_class_interval i JOIN object_revision r ON r.id=i.revision_id
                    WHERE i.class_id=:class AND r.id<>:revision AND i.started_at<:last
                      AND r.published_at + :seconds * interval '1 second'>:first
                ), observed AS (SELECT * FROM intervals WHERE lo<hi),
                totals AS (SELECT coalesce(sum(extract(epoch FROM hi-lo)),0)/3600 AS hours FROM observed),
                counts AS (
                    SELECT d.origin_region,count(*) AS reads FROM observed i JOIN demand_read d
                      ON d.revision_id=i.id AND d.served_at>=i.lo AND d.served_at<i.hi
                    WHERE d.origin_region IS NOT NULL GROUP BY d.origin_region
                )
                SELECT t.hours,c.origin_region,c.reads FROM totals t LEFT JOIN counts c ON true
                """)
                .param(
                    "first",
                    coverage.start
                ).param(
                    "last",
                    coverage.end
                ).param(
                    "seconds",
                    seconds
                ).param(
                    "class",
                    classId
                ).param(
                    "revision",
                    revisionId
                ).query(rs -> {
                    double hours = 0;
                    while (rs.next()) {
                        hours = rs.getDouble("hours");
                        String region = rs.getString("origin_region");
                        if (region != null) history.put(
                            region,
                            rs.getLong("reads")
                        );
                    }
                    return hours;
                });
        return new Result(
            observed.orElseGet(Map::of),
            Map.copyOf(history),
            objectHours,
            observed.isPresent()
        );
    }

    private Optional<Map<String, Double>> observedDemand(
        UUID jobId,
        UUID revisionId,
        Coverage coverage,
        long seconds
    ) {
        // A delayed worker must consume the rates frozen for this job, even if later signals have arrived.
        var frozen = jdbcClient.sql("""
                SELECT coalesce(CASE WHEN s.snapshot #>> '{window,complete}' IS DISTINCT FROM 'false'
                               AND r.published_at <= (s.decision->>'windowEnd')::timestamptz - :window * interval '1 second'
                               AND s.requested_at <= (s.decision->>'windowEnd')::timestamptz + :window * interval '1 second'
                           THEN s.decision->>'rates' END, 'null')
                FROM evaluation_signal s JOIN object_revision r ON r.id=s.revision_id
                WHERE s.signal_id=:job AND s.revision_id=:revision AND s.decision IS NOT NULL
                """).param(
                    "window",
                    seconds
                ).param(
                    "job",
                    jobId
                ).param(
                    "revision",
                    revisionId
                ).query(String.class).optional();
        if (frozen.isPresent()) {
            return Optional.ofNullable(objectMapper.readValue(
                frozen.get(),
                new TypeReference<Map<String, Double>>() {}
            ));
        }
        // An initial job has no scheduler window yet. Its first complete observation initializes the estimate.
        if (coverage.end == null) return Optional.empty();
        Instant until = coverage.end.toInstant();
        Instant start = until.minusSeconds(seconds);
        if (!coverage.contains(
            start,
            until
        ) || until.isBefore(Instant.now().minusSeconds(seconds))) return Optional.empty();
        var published = jdbcClient.sql("SELECT published_at FROM object_revision WHERE id=?")
                .param(revisionId).query(OffsetDateTime.class).single().toInstant();
        if (published.isAfter(start)) return Optional.empty();
        Map<String, Double> rates = new HashMap<>();
        reads(
            revisionId,
            start,
            until
        ).forEach((region, count) -> rates.put(
            region,
            count * 3600d / seconds
        ));
        return Optional.of(Map.copyOf(rates));
    }

    static OffsetDateTime time(Instant value) {
        return OffsetDateTime.ofInstant(
            value,
            ZoneOffset.UTC
        );
    }
}
