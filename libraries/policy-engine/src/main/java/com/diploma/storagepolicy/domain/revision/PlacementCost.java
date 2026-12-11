package com.diploma.storagepolicy.domain.revision;

import com.diploma.storagepolicy.domain.calculation.CostFunction;
import com.diploma.storagepolicy.domain.model.NetworkLink;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class PlacementCost {
    private static final double BYTES_PER_GB = 1_000_000_000d;

    private final CostFunction costFunction = new CostFunction();
    private final RevisionPolicyInput revisionPolicyInput;
    private final Map<String, Double> readsPerHour;
    private final Map<List<String>, NetworkLink> paths;

    PlacementCost(
        RevisionPolicyInput revisionPolicyInput,
        DemandEstimate demandEstimate,
        Map<List<String>, NetworkLink> paths
    ) {
        this.revisionPolicyInput = revisionPolicyInput;
        this.readsPerHour = new TreeMap<>(demandEstimate.readsPerHour());
        this.paths = paths;
    }

    record Score(
            double total,
            double availability,
            double storageAndTransfer,
            boolean complete
    ) {
    }

    Score evaluate(List<RevisionPlacement> placements) {
        double unavailability = 1;
        double storageCost = 0;
        double transferCost = 0;
        double migrationGb = 0;
        double cpuCost = 0;
        for (var copy : placements) {
            unavailability *= 1 - copy.region().availability();
            storageCost += copy.encodedBytes() / BYTES_PER_GB * copy.region().storageCostPerGb();
            transferCost += copy.transferCost();
            if (copy.source() != null) {
                migrationGb += copy.source().encodedBytes() / BYTES_PER_GB;
                if (!copy.source().profile().equals(copy.profile().code())) {
                    cpuCost += revisionPolicyInput.sourceBytes() / BYTES_PER_GB
                            * copy.profile().compressionCpuCost() * copy.region().cpuCostUnit();
                }
            }
        }
        double reads = 0;
        double latencySum = 0;
        double squaredLatencySum = 0;
        double readTrafficCost = 0;
        for (var entry : readsPerHour.entrySet()) {
            if (entry.getValue() == 0) {
                continue;
            }
            var route = closest(
                placements,
                entry.getKey()
            );
            if (route == null) {
                return new Score(
                    0,
                    1 - unavailability,
                    storageCost + transferCost,
                    false
                );
            }
            double count = entry.getValue();
            reads += count;
            latencySum += count * route.latency();
            squaredLatencySum += count * route.latency() * route.latency();
            readTrafficCost += count * route.transfer();
            cpuCost += count * route.copy().encodedBytes() / BYTES_PER_GB
                    * route.copy().profile().decompressionCpuCost() * route.copy().region().cpuCostUnit();
        }

        var parameters = revisionPolicyInput.parameters();
        double mean = reads == 0 ? 0 : latencySum / reads;
        double deviation = reads == 0 ? 0 : Math.sqrt(Math.max(
            0,
            squaredLatencySum / reads - mean * mean
        ));
        double latency = costFunction.riskAdjustedLatencyMs(
            mean,
            deviation,
            parameters
        );
        // Immutable revisions do not synchronize writes between ready copies.
        double total = parameters.latencyWeight() * costFunction.phi(
            latency,
            parameters.latencyBeta()
        )
                + parameters.storageWeight() * costFunction.phi(
                    storageCost,
                    parameters.storageBeta()
                )
                + parameters.networkWeight() * costFunction.phi(
                    readTrafficCost + transferCost,
                    parameters.networkBeta()
                )
                + parameters.cpuWeight() * costFunction.phi(
                    cpuCost,
                    parameters.cpuBeta()
                )
                + parameters.migrationWeight() * costFunction.phi(
                    migrationGb,
                    parameters.migrationBeta()
                );
        if (reads > 0) {
            total += parameters.latencyWeight() * costFunction.softplus((latency - revisionPolicyInput.latencySlaMs()) / 10);
        }
        double availability = 1 - unavailability;
        if (parameters.useAvailabilityPenalty()) {
            total += parameters.availabilityWeight()
                    * costFunction.softplus((revisionPolicyInput.availabilityRequirement() - availability) / 0.001);
        }
        if (parameters.useBudgetPenalty() && parameters.budgetLimit() != null) {
            double budget = parameters.budgetLimit();
            total += parameters.budgetWeight() * costFunction.softplus((total - budget) / Math.max(
                1,
                budget * 0.05
            ));
        }
        return new Score(
            total,
            availability,
            storageCost + transferCost,
            Double.isFinite(total)
        );
    }

    private record Route(RevisionPlacement copy, double latency, double transfer) {
    }

    private Route closest(
        List<RevisionPlacement> placements,
        String origin
    ) {
        Route best = null;
        for (var copy : placements) {
            boolean local = copy.region().code().equals(origin);
            NetworkLink link = paths.get(List.of(
                copy.region().code(),
                origin
            ));
            if (!local && link == null) {
                continue;
            }
            double latency = (local ? 0 : link.latencyMs()) + copy.profile().decompressionLatencyMs();
            double transfer = local ? 0 : link.transferCostPerGb() * copy.encodedBytes() / BYTES_PER_GB;
            if (best == null || latency < best.latency() || (latency == best.latency() && transfer < best.transfer())) {
                best = new Route(
                    copy,
                    latency,
                    transfer
                );
            }
        }
        return best;
    }
}
