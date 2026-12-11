package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.ConsistencyMode;
import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ModelParameters;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

public class CostFunction {

    private static final String NONE_COMPRESSION = "NONE";

    public CostBreakdown evaluate(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState state,
            ObjectState currentState
    ) {
        ModelParameters parameters = scenario.modelParameters();
        CompressionProfile compressionProfile = findCompressionProfile(
            scenario,
            state.compressionProfileCode()
        )
                .orElseGet(this::noneCompressionProfile);
        Map<String, Region> regions = mapRegions(scenario.regions());

        double effectiveSizeGb = effectiveSizeGb(
            objectClass,
            compressionProfile
        );
        double meanLatencyMs = meanLatencyMs(
            scenario,
            objectClass,
            state
        );
        double latencyDeviationMs = latencyDeviationMs(
            scenario,
            objectClass,
            state,
            meanLatencyMs
        );
        double riskAdjustedLatencyMs = riskAdjustedLatencyMs(
            meanLatencyMs,
            latencyDeviationMs,
            parameters
        );
        double availability = availability(
            state,
            regions
        );
        double storageCost = storageCost(
            objectClass,
            compressionProfile,
            state,
            regions
        );
        double networkReadCost = networkReadCost(
            scenario,
            objectClass,
            compressionProfile,
            state
        );
        double syncCost = syncCost(
            scenario,
            objectClass,
            compressionProfile,
            state
        );
        double cpuCost = cpuCost(
            objectClass,
            compressionProfile,
            state,
            currentState,
            regions,
            parameters
        );
        double migrationCost = migrationCost(
            objectClass,
            state,
            currentState,
            parameters
        );
        double slaPenalty = slaPenalty(
            objectClass,
            riskAdjustedLatencyMs,
            parameters
        );
        double availabilityPenalty = availabilityPenalty(
            objectClass,
            availability,
            parameters
        );
        double hotCompressionPenalty = hotCompressionPenalty(
            objectClass,
            compressionProfile,
            parameters
        );

        double weightedCostWithoutBudget = parameters.latencyWeight() * phi(
            riskAdjustedLatencyMs,
            parameters.latencyBeta()
        )
                + parameters.storageWeight() * phi(
                    storageCost,
                    parameters.storageBeta()
                )
                + parameters.networkWeight() * phi(
                    networkReadCost,
                    parameters.networkBeta()
                )
                + parameters.syncWeight() * phi(
                    syncCost,
                    parameters.syncBeta()
                )
                + parameters.cpuWeight() * phi(
                    cpuCost,
                    parameters.cpuBeta()
                )
                + parameters.migrationWeight() * phi(
                    migrationCost,
                    parameters.migrationBeta()
                )
                + slaPenalty
                + availabilityPenalty
                + hotCompressionPenalty;
        double budgetPenalty = budgetPenalty(
            weightedCostWithoutBudget,
            parameters
        );
        double totalCost = weightedCostWithoutBudget + budgetPenalty;

        return new CostBreakdown(
                effectiveSizeGb,
                meanLatencyMs,
                latencyDeviationMs,
                riskAdjustedLatencyMs,
                availability,
                storageCost,
                networkReadCost,
                syncCost,
                cpuCost,
                migrationCost,
                slaPenalty,
                availabilityPenalty,
                budgetPenalty,
                hotCompressionPenalty,
                totalCost
        );
    }

    public double smoothedReadRate(
        LoadProfile loadProfile,
        double smoothingFactor
    ) {
        if (loadProfile.previousSmoothedReadRate() != null && loadProfile.currentReadRate() != null) {
            return smoothingFactor * loadProfile.previousSmoothedReadRate()
                    + (1.0 - smoothingFactor) * loadProfile.currentReadRate();
        }
        return loadProfile.readRate();
    }

    public double totalSmoothedReadRate(
        ObjectClassProfile objectClass,
        ModelParameters parameters
    ) {
        return objectClass.loadProfiles().stream()
                .mapToDouble(loadProfile -> smoothedReadRate(
                    loadProfile,
                    parameters.smoothingFactor()
                ))
                .sum();
    }

    public double effectiveSizeGb(
        ObjectClassProfile objectClass,
        CompressionProfile compressionProfile
    ) {
        return objectClass.sizeGb() / compressionProfile.ratio();
    }

    public double meanLatencyMs(
        Scenario scenario,
        ObjectClassProfile objectClass,
        ObjectState state
    ) {
        ModelParameters parameters = scenario.modelParameters();
        double totalReadRate = totalSmoothedReadRate(
            objectClass,
            parameters
        );
        if (totalReadRate == 0) {
            return 0;
        }

        return objectClass.loadProfiles().stream()
                .mapToDouble(loadProfile -> {
                    double readShare = smoothedReadRate(
                        loadProfile,
                        parameters.smoothingFactor()
                    ) / totalReadRate;
                    return readShare * accessLatencyMs(
                        scenario,
                        loadProfile.regionCode(),
                        state
                    );
                })
                .sum();
    }

    public double latencyDeviationMs(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState state,
            double meanLatencyMs
    ) {
        ModelParameters parameters = scenario.modelParameters();
        double totalReadRate = totalSmoothedReadRate(
            objectClass,
            parameters
        );
        if (totalReadRate == 0) {
            return 0;
        }

        double variance = objectClass.loadProfiles().stream()
                .mapToDouble(loadProfile -> {
                    double readShare = smoothedReadRate(
                        loadProfile,
                        parameters.smoothingFactor()
                    ) / totalReadRate;
                    double delta = accessLatencyMs(
                        scenario,
                        loadProfile.regionCode(),
                        state
                    ) - meanLatencyMs;
                    return readShare * delta * delta;
                })
                .sum();
        return Math.sqrt(variance);
    }

    public double riskAdjustedLatencyMs(
        double meanLatencyMs,
        double latencyDeviationMs,
        ModelParameters parameters
    ) {
        if (!parameters.robustLatencyEnabled()) {
            return meanLatencyMs;
        }
        return meanLatencyMs + parameters.riskCoefficient() * latencyDeviationMs;
    }

    public double storageCost(
            ObjectClassProfile objectClass,
            CompressionProfile compressionProfile,
            ObjectState state,
            Map<String, Region> regions
    ) {
        double effectiveSizeGb = effectiveSizeGb(
            objectClass,
            compressionProfile
        );
        return state.placedRegions().stream()
                .map(regions::get)
                .filter(region -> region != null)
                .mapToDouble(region -> effectiveSizeGb * region.storageCostPerGb())
                .sum();
    }

    public double networkReadCost(
            Scenario scenario,
            ObjectClassProfile objectClass,
            CompressionProfile compressionProfile,
            ObjectState state
    ) {
        ModelParameters parameters = scenario.modelParameters();
        double effectiveSizeGb = effectiveSizeGb(
            objectClass,
            compressionProfile
        );
        return objectClass.loadProfiles().stream()
                .mapToDouble(loadProfile -> {
                    String selectedStoreRegion = selectedStoreRegion(
                        scenario,
                        loadProfile.regionCode(),
                        state
                    );
                    double transferCost = transferCostPerGb(
                        scenario.networkLinks(),
                        selectedStoreRegion,
                        loadProfile.regionCode()
                    );
                    return smoothedReadRate(
                        loadProfile,
                        parameters.smoothingFactor()
                    ) * effectiveSizeGb * transferCost;
                })
                .sum();
    }

    public double syncCost(
        Scenario scenario,
        ObjectClassProfile objectClass,
        CompressionProfile compressionProfile,
        ObjectState state
    ) {
        if (state.placedRegions().size() <= 1) {
            return 0;
        }

        String primaryRegion = state.placedRegions().getFirst();
        double effectiveSizeGb = effectiveSizeGb(
            objectClass,
            compressionProfile
        );
        double transferCostSum = state.placedRegions().stream()
                .filter(regionCode -> !regionCode.equals(primaryRegion))
                .mapToDouble(regionCode -> transferCostPerGb(
                    scenario.networkLinks(),
                    primaryRegion,
                    regionCode
                ))
                .sum();
        return objectClass.writeRate() * effectiveSizeGb * transferCostSum;
    }

    public double cpuCost(
            ObjectClassProfile objectClass,
            CompressionProfile compressionProfile,
            ObjectState state,
            ObjectState currentState,
            Map<String, Region> regions,
            ModelParameters parameters
    ) {
        double averageCpuCostUnit = state.placedRegions().stream()
                .map(regions::get)
                .filter(region -> region != null)
                .mapToDouble(Region::cpuCostUnit)
                .average()
                .orElse(0);
        double totalReadRate = totalSmoothedReadRate(
            objectClass,
            parameters
        );
        double compressionChanged = compressionChanged(
            currentState,
            state
        ) ? 1.0 : 0.0;
        return averageCpuCostUnit * (
                compressionChanged * compressionProfile.compressionCpuCost() * objectClass.sizeGb()
                        + totalReadRate * compressionProfile.decompressionCpuCost() * effectiveSizeGb(
                            objectClass,
                            compressionProfile
                        )
        );
    }

    public double migrationCost(
        ObjectClassProfile objectClass,
        ObjectState state,
        ObjectState currentState,
        ModelParameters parameters
    ) {
        if (currentState == null) {
            return 0;
        }

        Set<String> changedPlacement = new HashSet<>(state.placedRegions());
        for (String currentRegion : currentState.placedRegions()) {
            if (!changedPlacement.add(currentRegion)) {
                changedPlacement.remove(currentRegion);
            }
        }
        double compressionChanged = compressionChanged(
            currentState,
            state
        ) ? 1.0 : 0.0;
        return parameters.migrationWeight() * changedPlacement.size() * objectClass.sizeGb()
                + parameters.migrationWeight() * compressionChanged * objectClass.sizeGb();
    }

    public double availability(
        ObjectState state,
        Map<String, Region> regions
    ) {
        if (state.placedRegions().isEmpty()) {
            return 0;
        }

        double unavailableProduct = state.placedRegions().stream()
                .map(regions::get)
                .filter(region -> region != null)
                .mapToDouble(region -> 1.0 - region.availability())
                .reduce(
                    1.0,
                    (left, right) -> left * right
                );
        return 1.0 - unavailableProduct;
    }

    public double phi(
        double value,
        double beta
    ) {
        return Math.log1p(Math.max(
            0,
            value
        ) / beta);
    }

    public double softplus(double value) {
        if (value > 30) {
            return value;
        }
        if (value < -30) {
            return Math.exp(value);
        }
        return Math.log1p(Math.exp(value));
    }

    public Optional<CompressionProfile> findCompressionProfile(
        Scenario scenario,
        String code
    ) {
        if (code == null) {
            return Optional.empty();
        }
        return scenario.compressionProfiles().stream()
                .filter(profile -> profile.code().equalsIgnoreCase(code))
                .findFirst();
    }

    public Map<String, Region> mapRegions(List<Region> regions) {
        return regions.stream().collect(Collectors.toMap(
            Region::code,
            Function.identity()
        ));
    }

    private double accessLatencyMs(
        Scenario scenario,
        String requestRegion,
        ObjectState state
    ) {
        String selectedStoreRegion = selectedStoreRegion(
            scenario,
            requestRegion,
            state
        );
        double networkLatency = latencyMs(
            scenario.networkLinks(),
            requestRegion,
            selectedStoreRegion
        );
        double decompressionLatency = findCompressionProfile(
            scenario,
            state.compressionProfileCode()
        )
                .orElseGet(this::noneCompressionProfile)
                .decompressionLatencyMs();
        return networkLatency + decompressionLatency + consistencyLatencyMs(state.consistencyMode());
    }

    private String selectedStoreRegion(
        Scenario scenario,
        String requestRegion,
        ObjectState state
    ) {
        String routedRegion = state.routeByRequestRegion().get(requestRegion);
        if (routedRegion != null) {
            return routedRegion;
        }
        return state.placedRegions().stream()
                .min((left, right) -> Double.compare(
                        latencyMs(
                            scenario.networkLinks(),
                            requestRegion,
                            left
                        ),
                        latencyMs(
                            scenario.networkLinks(),
                            requestRegion,
                            right
                        )
                ))
                .orElse(requestRegion);
    }

    private double latencyMs(
        List<NetworkLink> networkLinks,
        String sourceRegion,
        String targetRegion
    ) {
        if (sourceRegion == null || targetRegion == null || sourceRegion.equals(targetRegion)) {
            return 0;
        }
        return networkLinks.stream()
                .filter(link -> link.sourceRegion().equals(sourceRegion) && link.targetRegion().equals(targetRegion))
                .findFirst()
                .map(NetworkLink::latencyMs)
                .orElse(0.0);
    }

    private double transferCostPerGb(
        List<NetworkLink> networkLinks,
        String sourceRegion,
        String targetRegion
    ) {
        if (sourceRegion == null || targetRegion == null || sourceRegion.equals(targetRegion)) {
            return 0;
        }
        return networkLinks.stream()
                .filter(link -> link.sourceRegion().equals(sourceRegion) && link.targetRegion().equals(targetRegion))
                .findFirst()
                .map(NetworkLink::transferCostPerGb)
                .orElse(0.0);
    }

    private double consistencyLatencyMs(ConsistencyMode consistencyMode) {
        return switch (consistencyMode) {
            case ASYNC -> 0;
            case QUORUM -> 5;
            case STRICT -> 15;
        };
    }

    private double slaPenalty(
        ObjectClassProfile objectClass,
        double riskAdjustedLatencyMs,
        ModelParameters parameters
    ) {
        return parameters.latencyWeight() * softplus((riskAdjustedLatencyMs - objectClass.latencySlaMs()) / 10.0);
    }

    private double availabilityPenalty(
        ObjectClassProfile objectClass,
        double availability,
        ModelParameters parameters
    ) {
        if (!parameters.useAvailabilityPenalty()) {
            return 0;
        }
        return parameters.availabilityWeight() * softplus((objectClass.availabilityRequirement() - availability) / 0.001);
    }

    private double budgetPenalty(
        double costWithoutBudgetPenalty,
        ModelParameters parameters
    ) {
        if (!parameters.useBudgetPenalty() || parameters.budgetLimit() == null) {
            return 0;
        }
        double tauB = Math.max(
            1.0,
            parameters.budgetLimit() * 0.05
        );
        return parameters.budgetWeight() * softplus((costWithoutBudgetPenalty - parameters.budgetLimit()) / tauB);
    }

    private double hotCompressionPenalty(
            ObjectClassProfile objectClass,
            CompressionProfile compressionProfile,
            ModelParameters parameters
    ) {
        double temperature = totalSmoothedReadRate(
            objectClass,
            parameters
        );
        double hot = 1.0 / (1.0 + Math.exp(-parameters.hotK() * (temperature - parameters.hotThreshold())));
        return parameters.cpuWeight() * hot * compressionProfile.complexity();
    }

    private boolean compressionChanged(
        ObjectState currentState,
        ObjectState state
    ) {
        return currentState != null
                && !normalizedCompressionCode(currentState.compressionProfileCode()).equals(normalizedCompressionCode(state.compressionProfileCode()));
    }

    private String normalizedCompressionCode(String code) {
        return code == null ? NONE_COMPRESSION : code.toUpperCase();
    }

    private CompressionProfile noneCompressionProfile() {
        return new CompressionProfile(
            NONE_COMPRESSION,
            1.0,
            0,
            0,
            0,
            0
        );
    }
}
