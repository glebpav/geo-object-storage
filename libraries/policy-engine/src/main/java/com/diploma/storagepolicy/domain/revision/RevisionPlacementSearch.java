package com.diploma.storagepolicy.domain.revision;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.NetworkLink;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class RevisionPlacementSearch {
    private final RevisionPolicyInput revisionPolicyInput;
    private final DemandEstimate demandEstimate;
    private final PlacementCost placementCost;
    private final Map<String, RevisionPlacement> actual = new TreeMap<>();
    private final Map<List<String>, NetworkLink> paths = new HashMap<>();
    private final List<List<RevisionPlacement>> options = new ArrayList<>();
    private final int mandatoryCount;
    private final boolean constraintViolation;
    private final PlacementCost.Score currentScore;
    private Choice best;

    public RevisionPlacementSearch(
        RevisionPolicyInput revisionPolicyInput,
        DemandEstimate demandEstimate
    ) {
        this.revisionPolicyInput = revisionPolicyInput;
        this.demandEstimate = demandEstimate;
        revisionPolicyInput.links().forEach(link -> paths.put(
            List.of(
                link.sourceRegion(),
                link.targetRegion()
            ),
            link
        ));
        placementCost = new PlacementCost(
            revisionPolicyInput,
            demandEstimate,
            paths
        );
        var copies = new HashMap<String, RevisionPolicyInput.Copy>();
        revisionPolicyInput.copies().forEach(copy -> copies.put(
            copy.region(),
            copy
        ));
        var profiles = new TreeMap<String, CompressionProfile>();
        revisionPolicyInput.profiles().forEach(profile -> profiles.put(
            profile.code(),
            profile
        ));
        var regions = revisionPolicyInput.regions().stream()
                .sorted(Comparator.comparing(RevisionPolicyInput.Region::code))
                .toList();
        int eligibleReady = 0;
        for (var region : regions) {
            var copy = copies.get(region.code());
            if (copy != null) {
                actual.put(
                    region.code(),
                    new RevisionPlacement(
                        region,
                        profiles.get(copy.profile()),
                        copy.encodedBytes(),
                        null,
                        0
                    )
                );
            }
            if (region.allowed()) {
                if (copy != null) {
                    eligibleReady++;
                }
                var list = choices(
                    region,
                    profiles
                );
                if (!list.isEmpty()) {
                    options.add(list);
                }
            }
        }
        mandatoryCount = Math.min(
            revisionPolicyInput.minReplicas(),
            options.size()
        );
        constraintViolation = eligibleReady < revisionPolicyInput.minReplicas()
                || actual.size() > revisionPolicyInput.maxReplicas()
                || actual.size() != eligibleReady;
        currentScore = placementCost.evaluate(List.copyOf(actual.values()));
    }

    public RevisionPolicyResult calculate() {
        if (actual.isEmpty()) {
            return new RevisionPolicyResult(
                List.of(),
                revisionPolicyInput.minReplicas(),
                demandEstimate.source(),
                null,
                "NO_READY_SOURCE"
            );
        }
        search(
            0,
            new ArrayList<>()
        );
        if (best == null) {
            String reason = constraintViolation ? "INSUFFICIENT_ELIGIBLE_REGIONS" : "UNCHANGED";
            return result(
                List.copyOf(actual.values()),
                currentScore,
                reason
            );
        }
        var chosen = new ArrayList<>(best.placements());
        if (chosen.size() < revisionPolicyInput.minReplicas()) {
            // Keep existing sources outside the new policy until sufficient allowed copies can be registered.
            actual.values().stream().filter(p -> !p.region().allowed()).forEach(chosen::add);
            chosen.sort(Comparator.comparing(p -> p.region().code()));
            return result(
                chosen,
                placementCost.evaluate(chosen),
                "INSUFFICIENT_ELIGIBLE_REGIONS"
            );
        }
        String reason = constraintViolation ? "RESTORE_CONSTRAINTS" : "LOWER_COST";
        return result(
            chosen,
            best.score(),
            reason
        );
    }

    private RevisionPolicyResult result(
        List<RevisionPlacement> chosen,
        PlacementCost.Score score,
        String reason
    ) {
        int allowedCount = (int) chosen.stream().filter(p -> p.region().allowed()).count();
        return new RevisionPolicyResult(
            chosen.stream().map(RevisionPlacement::target).toList(),
            Math.max(
                0,
                revisionPolicyInput.minReplicas() - allowedCount
            ),
            demandEstimate.source(),
            score.complete() ? score.total() : null,
            reason
        );
    }

    private List<RevisionPlacement> choices(
        RevisionPolicyInput.Region region,
        Map<String, CompressionProfile> profiles
    ) {
        var list = new ArrayList<RevisionPlacement>();
        var existing = actual.get(region.code());
        for (var profile : profiles.values()) {
            if (existing != null && existing.profile().code().equals(profile.code())) {
                list.add(existing);
                continue;
            }
            if (!region.writable() || (!profile.code().equals("NONE")
                    && profile.ratio() < revisionPolicyInput.parameters().minimumCompressionRatio())) {
                continue;
            }
            RevisionPlacement target = cheapestTransfer(
                region,
                profile
            );
            if (target != null) {
                list.add(target);
            }
        }
        return list;
    }

    private RevisionPlacement cheapestTransfer(
        RevisionPolicyInput.Region region,
        CompressionProfile profile
    ) {
        RevisionPlacement option = null;
        for (var source : revisionPolicyInput.copies()) {
            boolean local = source.region().equals(region.code());
            var link = paths.get(List.of(
                source.region(),
                region.code()
            ));
            if (!local && link == null) {
                continue;
            }
            long bytes = source.profile().equals(profile.code()) ? source.encodedBytes()
                    : (long) Math.ceil(revisionPolicyInput.sourceBytes() / profile.ratio());
            if (bytes > region.freeBytes()) {
                continue;
            }
            double fee = local ? 0 : source.encodedBytes() / 1_000_000_000d * link.transferCostPerGb();
            if (option == null || fee < option.transferCost()
                    || (fee == option.transferCost() && source.region().compareTo(option.source().region()) < 0)) {
                option = new RevisionPlacement(
                    region,
                    profile,
                    bytes,
                    source,
                    fee
                );
            }
        }
        return option;
    }

    private void search(
        int index,
        List<RevisionPlacement> chosen
    ) {
        if (chosen.size() + options.size() - index < mandatoryCount) {
            return;
        }
        if (index == options.size()) {
            consider(chosen);
            return;
        }
        var optionsHere = options.get(index);
        boolean keepReady = constraintViolation && actual.size() <= revisionPolicyInput.minReplicas()
                && actual.containsKey(optionsHere.getFirst().region().code());
        if (!keepReady) {
            search(
                index + 1,
                chosen
            );
        }
        int limit = revisionPolicyInput.maxReplicas();
        if (constraintViolation && actual.size() <= revisionPolicyInput.minReplicas()) {
            limit = mandatoryCount;
        } else if (demandEstimate.source() == DemandEstimate.Source.UNKNOWN) {
            limit = Math.min(
                limit,
                Math.max(
                    mandatoryCount,
                    actual.size()
                )
            );
        }
        if (chosen.size() < limit) {
            for (var option : optionsHere) {
                chosen.add(option);
                search(
                    index + 1,
                    chosen
                );
                chosen.removeLast();
            }
        }
    }

    private void consider(List<RevisionPlacement> chosen) {
        if (chosen.size() < mandatoryCount || chosen.isEmpty()) {
            return;
        }
        var score = placementCost.evaluate(chosen);
        int removed = actual.size();
        int changes = 0;
        double threshold = 0;
        var parameters = revisionPolicyInput.parameters();
        for (var placement : chosen) {
            var old = actual.get(placement.region().code());
            if (old != null) {
                removed--;
            }
            if (placement.source() != null) {
                changes++;
                threshold = Math.max(
                    threshold,
                    old == null ? parameters.addReplicaThreshold() : parameters.compressionChangeThreshold()
                );
            }
        }
        if (removed > 0) {
            changes += removed;
            threshold = Math.max(
                threshold,
                parameters.deleteReplicaThreshold()
            );
        }
        if (!constraintViolation && (!currentScore.complete() || !score.complete()
                || currentScore.total() - score.total() <= threshold
                || demandEstimate.source() == DemandEstimate.Source.UNKNOWN)) {
            return;
        }
        Choice candidate = new Choice(
            List.copyOf(chosen),
            score,
            changes
        );
        if (best == null || compare(
            candidate,
            best
        ) < 0) {
            best = candidate;
        }
    }

    private int compare(
        Choice left,
        Choice right
    ) {
        int order = Boolean.compare(
            right.score().complete(),
            left.score().complete()
        );
        if (order == 0 && (demandEstimate.source() == DemandEstimate.Source.UNKNOWN || !left.score().complete())) {
            order = Double.compare(
                right.score().availability(),
                left.score().availability()
            );
            if (order == 0) {
                order = Double.compare(
                    left.score().storageAndTransfer(),
                    right.score().storageAndTransfer()
                );
            }
        }
        if (order == 0) {
            order = Double.compare(
                left.score().total(),
                right.score().total()
            );
        }
        if (order == 0) {
            order = Integer.compare(
                left.changes(),
                right.changes()
            );
        }
        if (order == 0) {
            order = java.util.Arrays.compare(
                left.placements().toArray(RevisionPlacement[]::new),
                right.placements().toArray(RevisionPlacement[]::new),
                Comparator.comparing((RevisionPlacement p) -> p.region().code()).thenComparing(p -> p.profile().code())
            );
        }
        return order;
    }

    private record Choice(
            List<RevisionPlacement> placements,
            PlacementCost.Score score,
            int changes
    ) {
    }
}
