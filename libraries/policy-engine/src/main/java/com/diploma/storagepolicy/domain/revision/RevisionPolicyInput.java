package com.diploma.storagepolicy.domain.revision;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.ModelParameters;
import com.diploma.storagepolicy.domain.model.NetworkLink;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Immutable snapshot. Rates and storage prices use one object-hour as their horizon. */
public record RevisionPolicyInput(
        long sourceBytes,
        int minReplicas,
        int maxReplicas,
        List<Region> regions,
        List<Copy> copies,
        List<NetworkLink> links,
        List<History> classHistory,
        Map<String, Double> configuredReadsPerHour,
        Map<String, Double> observedReadsPerHour,
        double minHistoryObjectHours,
        List<CompressionProfile> profiles,
        ModelParameters parameters,
        double latencySlaMs,
        double availabilityRequirement
) {
    public RevisionPolicyInput {
        if (sourceBytes < 0 || minReplicas < 1 || maxReplicas < minReplicas) {
            throw new IllegalArgumentException("Invalid size or replica bounds");
        }
        nonnegative(minHistoryObjectHours);
        nonnegative(latencySlaMs);
        probability(availabilityRequirement);
        regions = List.copyOf(regions);
        copies = List.copyOf(copies);
        links = List.copyOf(links);
        classHistory = List.copyOf(classHistory);
        profiles = List.copyOf(profiles);
        parameters = parameters == null ? ModelParameters.defaults() : parameters;
        validateParameters(parameters);
        Set<String> regionCodes = new HashSet<>();
        for (Region region : regions) {
            if (!regionCodes.add(region.code())) {
                throw new IllegalArgumentException("Duplicate region");
            }
        }
        Set<String> profileCodes = new HashSet<>();
        for (CompressionProfile profile : profiles) {
            if (profile.code() == null || profile.code().isBlank() || !profileCodes.add(profile.code())) {
                throw new IllegalArgumentException("Missing or duplicate compression profile");
            }
            positive(profile.ratio());
            nonnegative(profile.compressionCpuCost());
            nonnegative(profile.decompressionCpuCost());
            nonnegative(profile.decompressionLatencyMs());
            nonnegative(profile.complexity());
        }
        if (!profileCodes.contains("NONE")) {
            throw new IllegalArgumentException("Missing NONE compression profile");
        }
        Set<String> readyRegions = new HashSet<>();
        Set<UUID> representationIds = new HashSet<>();
        for (Copy copy : copies) {
            if (!regionCodes.contains(copy.region()) || !profileCodes.contains(copy.profile())
                    || !readyRegions.add(copy.region()) || !representationIds.add(copy.representationId())) {
                throw new IllegalArgumentException("Invalid ready representation");
            }
        }
        Set<List<String>> paths = new HashSet<>();
        for (NetworkLink link : links) {
            if (!regionCodes.contains(link.sourceRegion()) || !regionCodes.contains(link.targetRegion())
                    || !paths.add(List.of(
                        link.sourceRegion(),
                        link.targetRegion()
                    ))) {
                throw new IllegalArgumentException("Invalid or duplicate directed network path");
            }
            nonnegative(link.latencyMs());
            nonnegative(link.transferCostPerGb());
        }
        for (History row : classHistory) {
            if (!regionCodes.contains(row.region())) {
                throw new IllegalArgumentException("Unknown history region");
            }
        }
        configuredReadsPerHour = checkedRates(
            configuredReadsPerHour,
            regionCodes
        );
        observedReadsPerHour = checkedRates(
            observedReadsPerHour,
            regionCodes
        );
    }

    public record Region(
            String code,
            boolean allowed,
            boolean writable,
            long freeBytes,
            double storageCostPerGb,
            double availability,
            double cpuCostUnit
    ) {
        public Region {
            if (code == null || code.isBlank() || freeBytes < 0) {
                throw new IllegalArgumentException("Invalid region identity or capacity");
            }
            nonnegative(storageCostPerGb);
            nonnegative(cpuCostUnit);
            probability(availability);
        }
    }

    public record Copy(
            String region,
            UUID representationId,
            String profile,
            long encodedBytes
    ) {
        public Copy {
            Objects.requireNonNull(representationId);
            if (encodedBytes < 0) {
                throw new IllegalArgumentException("Negative encoded size");
            }
        }
    }

    public record History(
            String region,
            long reads,
            double observedObjectHours
    ) {
        public History {
            nonnegative(observedObjectHours);
            if (reads < 0 || (reads > 0 && observedObjectHours == 0)) {
                throw new IllegalArgumentException("Invalid observed read count");
            }
        }
    }

    private static Map<String, Double> checkedRates(
        Map<String, Double> rates,
        Set<String> regions
    ) {
        if (rates == null) {
            return null;
        }
        if (!regions.containsAll(rates.keySet())) {
            throw new IllegalArgumentException("Unknown demand region");
        }
        rates.values().forEach(RevisionPolicyInput::nonnegative);
        return Map.copyOf(rates);
    }

    private static void validateParameters(ModelParameters parameters) {
        double[] scales = {
                parameters.latencyBeta(), parameters.storageBeta(), parameters.networkBeta(),
                parameters.syncBeta(), parameters.cpuBeta(), parameters.migrationBeta(),
                parameters.minimumCompressionRatio()
        };
        for (double scale : scales) {
            positive(scale);
        }
        double[] nonnegativeValues = {
                parameters.latencyWeight(), parameters.storageWeight(), parameters.networkWeight(),
                parameters.syncWeight(), parameters.cpuWeight(), parameters.migrationWeight(),
                parameters.availabilityWeight(), parameters.budgetWeight(), parameters.riskCoefficient(),
                parameters.addReplicaThreshold(), parameters.deleteReplicaThreshold(),
                parameters.compressionChangeThreshold(), parameters.hotK(), parameters.hotThreshold()
        };
        for (double value : nonnegativeValues) {
            nonnegative(value);
        }
        probability(parameters.smoothingFactor());
        if (parameters.budgetLimit() != null) {
            nonnegative(parameters.budgetLimit());
        }
    }

    private static void positive(double value) {
        if (!Double.isFinite(value) || value <= 0) {
            throw new IllegalArgumentException("Expected a positive finite value");
        }
    }

    private static void nonnegative(double value) {
        if (!Double.isFinite(value) || value < 0) {
            throw new IllegalArgumentException("Expected a nonnegative finite value");
        }
    }

    private static void probability(double value) {
        nonnegative(value);
        if (value > 1) {
            throw new IllegalArgumentException("Probability above one");
        }
    }
}
