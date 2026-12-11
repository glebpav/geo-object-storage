package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.PolicyDemandSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
public class PolicyInputs {
    public record Context(
            UUID revisionId,
            UUID classId,
            long classVersion,
            long configVersion,
            long catalogRevision,
            long sourceBytes,
            int minReplicas,
            int maxReplicas,
            String allowedRegions) {}

    record Region(
            String code,
            boolean allowed,
            boolean writable,
            long freeBytes,
            double storageCostPerGb,
            double availability,
            double cpuCostUnit) {}

    record Copy(String region, UUID representationId, String profile, long encodedBytes) {}

    record Link(
            String sourceRegion, String targetRegion, double latencyMs, double transferCostPerGb) {}

    record History(String region, long reads, double observedObjectHours) {}

    record Profile(
            String code,
            double ratio,
            double compressionCpuCost,
            double decompressionCpuCost,
            double decompressionLatencyMs,
            double complexity) {}

    record Rate(String region, double rate) {}

    private final JdbcClient jdbcClient;
    private final ObjectProvider<PolicyDemandSource> objectProvider;

    public PolicyInputs(
        JdbcClient jdbcClient,
        ObjectProvider<PolicyDemandSource> objectProvider
    ) {
        this.jdbcClient = jdbcClient;
        this.objectProvider = objectProvider;
    }

    public long configVersion() {
        var provider = objectProvider.getIfAvailable();
        return provider == null ? 1 : provider.configVersion();
    }

    Map<String, Object> load(
        UUID jobId,
        Context context
    ) {
        var inputs = new HashMap<String, Object>();
        inputs.put(
            "sourceBytes",
            context.sourceBytes()
        );
        inputs.put(
            "minReplicas",
            context.minReplicas()
        );
        inputs.put(
            "maxReplicas",
            context.maxReplicas()
        );
        var regions =
                jdbcClient
                        .sql(
                                """
                                SELECT g.id AS code, (?::text IS NULL OR g.id=ANY(string_to_array(?,','))) AS allowed,
                                       (g.state='SERVING' AND m.region_id IS NOT NULL) AS writable,
                                       coalesce(m.free_bytes,0) AS "freeBytes",coalesce(m.storage_price,0) AS "storageCostPerGb",
                                       coalesce(m.availability,0) AS availability,coalesce(m.cpu_price,0) AS "cpuCostUnit"
                                FROM region g LEFT JOIN model_region_input m ON m.region_id=g.id ORDER BY g.id
                                """)
                        .params(
                            context.allowedRegions(),
                            context.allowedRegions()
                        )
                        .query(Region.class)
                        .list();
        inputs.put(
            "regions",
            regions
        );
        inputs.put(
            "copies",
            jdbcClient
                        .sql(
                                """
                                SELECT region_id AS region,id AS "representationId",profile,encoded_length AS "encodedBytes"
                                FROM object_representation WHERE revision_id=? AND state='READY' ORDER BY region_id
                                """)
                        .param(context.revisionId())
                        .query(Copy.class)
                        .list()
        );
        inputs.put(
            "links",
            jdbcClient
                        .sql(
                                """
                                SELECT source AS "sourceRegion",destination AS "targetRegion",latency_ms AS "latencyMs",
                                       transfer_price AS "transferCostPerGb" FROM model_link
                                WHERE source IN (SELECT id FROM region) AND destination IN (SELECT id FROM region)
                                ORDER BY source,destination
                                """)
                        .query(Link.class)
                        .list()
        );
        var history =
                jdbcClient
                        .sql(
                                """
                                SELECT region_id AS region, reads,object_hours AS "observedObjectHours"
                                FROM class_demand_hour WHERE class_id=?
                                """)
                        .param(context.classId())
                        .query(History.class)
                        .list();
        var provider = objectProvider.getIfAvailable();
        if (provider != null) {
            var facts = provider.facts(
                jobId,
                context.revisionId(),
                context.classId()
            );
            if (facts.complete()) {
                inputs.put(
                    "observedReadsPerHour",
                    facts.observedRates()
                );
            }
            if (facts.objectHours() > 0) {
                history =
                        regions.stream()
                                .map(
                                        region ->
                                                new History(
                                                    region.code(),
                                                    facts.historyReads()
                                                                .getOrDefault(
                                                                    region.code(),
                                                                    0L
                                                                ),
                                                    facts.objectHours()
                                                ))
                                .toList();
            }
        }
        inputs.put(
            "classHistory",
            history
        );
        var rates =
                jdbcClient
                        .sql(
                                "SELECT region_id AS region, reads_per_hour AS rate FROM"
                                    + " class_demand_profile WHERE class_id=?")
                        .param(context.classId())
                        .query(Rate.class)
                        .list();
        if (!rates.isEmpty()) {
            inputs.put(
                "configuredReadsPerHour",
                rates.stream().collect(Collectors.toMap(
                    Rate::region,
                    Rate::rate
                ))
            );
        }
        var config =
                provider == null
                        ? new PolicyDemandSource.ModelConfig(
                            null,
                            24,
                            100,
                            0.99
                        )
                        : provider.modelConfig(context.configVersion());
        inputs.put(
            "minHistoryObjectHours",
            config.minHistoryObjectHours()
        );
        inputs.put(
            "latencySlaMs",
            config.latencySlaMs()
        );
        inputs.put(
            "availabilityRequirement",
            config.availabilityRequirement()
        );
        inputs.put(
            "parameters",
            config.parameters()
        );
        inputs.put(
            "profiles",
            jdbcClient
                        .sql(
                                """
                                SELECT code,ratio,compression_cpu_cost AS "compressionCpuCost",decompression_cpu_cost AS "decompressionCpuCost",
                                       decompression_latency_ms AS "decompressionLatencyMs",complexity FROM model_compression_profile ORDER BY code
                                """)
                        .query(Profile.class)
                        .list()
        );
        return inputs;
    }
}
