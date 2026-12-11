package io.geostore.control.adapter.consoleadmin;

import io.geostore.control.adapter.scheduling.EvaluationSignals;
import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Repository
public class JdbcConsoleConfiguration implements ConsoleConfiguration {
    private final JdbcClient jdbcClient;
    private final EvaluationSignals evaluationSignals;
    private final String fallback;
    private static final String READ_CLASS =
            """
            SELECT c.class_id,c.name,v.version,v.min_replicas,v.max_replicas,v.allowed_regions,
                   d.region_id,d.reads_per_hour FROM storage_class c JOIN storage_class_version v USING(class_id)
            LEFT JOIN class_demand_profile d ON d.class_id=c.class_id WHERE v.is_current
            """;

    public JdbcConsoleConfiguration(
        JdbcClient jdbcClient,
        EvaluationSignals evaluationSignals,
        @Value("${SDK_FALLBACK_REGION:A}") String fallback
    ) {
        this.jdbcClient = jdbcClient;
        this.evaluationSignals = evaluationSignals;
        this.fallback = fallback;
    }

    private void require(
        UUID actor,
        String permission
    ) {
        if (jdbcClient
                .sql("SELECT 1 FROM system_grant WHERE subject_id=? AND permission_key=?")
                .params(
                    actor,
                    permission
                )
                .query(Integer.class)
                .optional()
                .isEmpty()) {
            throw new AccessDeniedException("Administration permission required");
        }
    }

    @Override
    public Routing currentRouting() {
        return jdbcClient
                .sql(
                        """
                        SELECT version,COALESCE(fallback_region_id,?) AS fallback_region,freshness_ms,min_probe_pause_ms,
                               probe_size_bytes AS probe_bytes,probe_budget_bytes,budget_window_ms
                        FROM routing_config ORDER BY version DESC LIMIT 1
                        """)
                .param(fallback)
                .query(Routing.class)
                .single();
    }

    @Override
    public Routing routing(UUID actor) {
        require(
            actor,
            "MANAGE_REGIONS"
        );
        return currentRouting();
    }

    @Override
    @Transactional
    public Routing saveRouting(
        UUID actor,
        Routing r
    ) {
        require(
            actor,
            "MANAGE_REGIONS"
        );
        if (r.fallbackRegion() == null
                || r.freshnessMs() < 1
                || r.minProbePauseMs() < 1
                || r.budgetWindowMs() < 1
                || r.probeBytes() < 1
                || r.probeBytes() > 16 * 1024 * 1024
                || r.probeBudgetBytes() < r.probeBytes()) throw new IllegalArgumentException();
        if (jdbcClient
                .sql("SELECT 1 FROM region WHERE id=? AND state='SERVING'")
                .param(r.fallbackRegion())
                .query(Integer.class)
                .optional()
                .isEmpty()) {
            throw new IllegalArgumentException("Fallback must be serving");
        }
        lock(7929411);
        if (currentRouting().version() != r.version()) throw new Conflict();
        jdbcClient
                .sql(
                        """
                        INSERT INTO routing_config(version,fallback_region_id,freshness_ms,min_probe_pause_ms,
                          probe_size_bytes,probe_budget_bytes,budget_window_ms,updated_by) VALUES (?,?,?,?,?,?,?,?)
                        """)
                .params(
                    r.version() + 1,
                    r.fallbackRegion(),
                    r.freshnessMs(),
                    r.minProbePauseMs(),
                    r.probeBytes(),
                    r.probeBudgetBytes(),
                    r.budgetWindowMs(),
                    actor
                )
                .update();
        return currentRouting();
    }

    private void lock(long id) {
        jdbcClient
                .sql("SELECT pg_advisory_xact_lock(?)")
                .param(id)
                .query((rs, row) -> true)
                .single();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ClassSpec> classes(UUID actor) {
        require(
            actor,
            "MANAGE_POLICY"
        );
        return readClasses(null);
    }

    private List<ClassSpec> readClasses(UUID id) {
        var sql =
                jdbcClient.sql(
                        READ_CLASS
                                + (id == null ? "" : " AND c.class_id=?")
                                + " ORDER BY c.name,c.class_id,d.region_id");
        if (id != null) sql = sql.param(id);
        return sql.query(
                rs -> {
                    var classes = new LinkedHashMap<UUID, ClassSpec>();
                    while (rs.next()) {
                        var classId = rs.getObject(
                            "class_id",
                            UUID.class
                        );
                        var spec = classes.get(classId);
                        if (spec == null) {
                            String regions = rs.getString("allowed_regions");
                            spec =
                                    new ClassSpec(
                                        classId,
                                        rs.getString("name"),
                                        rs.getLong("version"),
                                        rs.getInt("min_replicas"),
                                        rs.getInt("max_replicas"),
                                        regions == null
                                                    ? List.of()
                                                    : List.of(regions.split(",")),
                                        new LinkedHashMap<>()
                                    );
                            classes.put(
                                classId,
                                spec
                            );
                        }
                        var region = rs.getString("region_id");
                        if (region != null)
                            spec.demandProfile().put(
                                region,
                                rs.getDouble("reads_per_hour")
                            );
                    }
                    return List.copyOf(classes.values());
                });
    }

    @Override
    @Transactional
    public ClassSpec saveClass(
        UUID actor,
        ClassEdit edit
    ) {
        require(
            actor,
            "MANAGE_POLICY"
        );
        if (edit.name() == null
                || edit.name().isBlank()
                || edit.name().length() > 100
                || edit.minReplicas() < 1
                || edit.maxReplicas() < edit.minReplicas()
                || edit.allowedRegions() == null
                || edit.demandProfile() == null
                || edit.demandProfile().values().stream()
                        .anyMatch(v -> v == null || !Double.isFinite(v) || v < 0)) {
            throw new IllegalArgumentException("Invalid storage class");
        }
        var regions = jdbcClient.sql("SELECT id FROM region").query(String.class).list();
        if (!regions.containsAll(edit.allowedRegions())
                || !regions.containsAll(edit.demandProfile().keySet())
                || new HashSet<>(edit.allowedRegions()).size() != edit.allowedRegions().size()) {
            throw new IllegalArgumentException("Invalid region list");
        }
        if (!edit.allowedRegions().isEmpty() && edit.allowedRegions().size() < edit.minReplicas())
            throw new IllegalArgumentException("Too few allowed regions");
        lock(7929412);
        UUID id = edit.id() == null ? UUID.randomUUID() : edit.id();
        long version = 1;
        if (edit.id() == null && edit.expectedVersion() != null
                || edit.id() != null && edit.expectedVersion() == null)
            throw new IllegalArgumentException();
        if (edit.id() != null) {
            var current = readClasses(id).stream().findFirst().orElseThrow(Missing::new);
            if (current.version() != edit.expectedVersion()) throw new Conflict();
            version = current.version() + 1;
            jdbcClient
                    .sql(
                            "UPDATE storage_class_version SET is_current=false WHERE class_id=? AND"
                                    + " is_current")
                    .param(id)
                    .update();
        }
        var collision =
                jdbcClient
                        .sql("SELECT 1 FROM storage_class WHERE name=? AND class_id<>?")
                        .params(
                            edit.name().strip(),
                            id
                        )
                        .query(Integer.class)
                        .optional();
        if (collision.isPresent()) throw new Conflict();
        jdbcClient
                .sql(
                        "INSERT INTO storage_class(class_id,name) VALUES (?,?) ON"
                                + " CONFLICT(class_id) DO UPDATE SET name=EXCLUDED.name")
                .params(
                    id,
                    edit.name().strip()
                )
                .update();
        jdbcClient
                .sql(
                        """
                        INSERT INTO storage_class_version(class_id,version,min_replicas,max_replicas,allowed_regions,is_current)
                        VALUES (?,?,?,?,?,true)
                        """)
                .params(
                    id,
                    version,
                    edit.minReplicas(),
                    edit.maxReplicas(),
                    edit.allowedRegions().isEmpty()
                                ? null
                                : String.join(
                                    ",",
                                    edit.allowedRegions()
                                )
                )
                .update();
        jdbcClient.sql("DELETE FROM class_demand_profile WHERE class_id=?").param(id).update();
        edit.demandProfile()
                .forEach(
                        (region, rate) ->
                                jdbcClient
                                        .sql("INSERT INTO class_demand_profile VALUES (?,?,?)")
                                        .params(
                                            id,
                                            region,
                                            rate
                                        )
                                        .update());
        if (version > 1) evaluationSignals.changedClass(
            id,
            UUID.randomUUID()
        );
        return readClasses(id).getFirst();
    }

    @Override
    @Transactional
    public void archiveClass(
        UUID actor,
        UUID id,
        long expectedVersion
    ) {
        require(
            actor,
            "MANAGE_POLICY"
        );
        lock(7929412);
        jdbcClient
                .sql(
                        "SELECT version FROM storage_class_version WHERE class_id=? AND is_current"
                                + " FOR UPDATE")
                .param(id)
                .query(Long.class)
                .optional()
                .orElseThrow(Missing::new);
        var current = readClasses(id).stream().findFirst().orElseThrow(Missing::new);
        if (current.version() != expectedVersion
                || id.equals(UUID.fromString("10000000-0000-4000-8000-000000000001")))
            throw new Conflict();
        var inUse =
                jdbcClient
                        .sql("SELECT EXISTS(SELECT 1 FROM object_head WHERE storage_class_id=?)")
                        .param(id)
                        .query(Boolean.class)
                        .single();
        if (inUse) throw new Conflict();
        jdbcClient
                .sql(
                        "UPDATE storage_class_version SET is_current=false WHERE class_id=? AND"
                                + " is_current")
                .param(id)
                .update();
    }
}
