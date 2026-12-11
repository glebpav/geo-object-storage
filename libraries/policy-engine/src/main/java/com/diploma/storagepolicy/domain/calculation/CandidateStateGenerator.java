package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.ConsistencyMode;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class CandidateStateGenerator {

    public List<CandidateState> generate(
        Scenario scenario,
        ObjectClassProfile objectClass,
        ObjectState currentState
    ) {
        List<CandidateState> candidates = new ArrayList<>();
        Set<StateKey> seen = new LinkedHashSet<>();

        addCandidate(
            candidates,
            seen,
            new CandidateState(
                CandidateOperation.CURRENT,
                withRouting(
                    scenario,
                    objectClass,
                    currentState
                ),
                null,
                currentState.compressionProfileCode()
            )
        );

        for (Region region : scenario.regions()) {
            if (!currentState.placedRegions().contains(region.code())) {
                addCandidate(
                    candidates,
                    seen,
                    addRegionCandidate(
                        scenario,
                        objectClass,
                        currentState,
                        region.code()
                    )
                );
            }
        }

        for (String regionCode : currentState.placedRegions()) {
            addCandidate(
                candidates,
                seen,
                deleteRegionCandidate(
                    scenario,
                    objectClass,
                    currentState,
                    regionCode
                )
            );
        }

        for (CompressionProfile profile : scenario.compressionProfiles()) {
            if (!profile.code().equalsIgnoreCase(currentState.compressionProfileCode())) {
                addCandidate(
                    candidates,
                    seen,
                    compressionCandidate(
                        scenario,
                        objectClass,
                        currentState,
                        profile.code()
                    )
                );
            }
        }

        return List.copyOf(candidates);
    }

    public CandidateState addRegionCandidate(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState,
            String regionCode
    ) {
        List<String> placedRegions = new ArrayList<>(currentState.placedRegions());
        if (!placedRegions.contains(regionCode)) {
            placedRegions.add(regionCode);
        }
        ObjectState state = stateWithPlacementAndCompression(
            scenario,
            objectClass,
            currentState,
            placedRegions,
            currentState.compressionProfileCode()
        );
        return new CandidateState(
            CandidateOperation.ADD_REGION,
            state,
            regionCode,
            currentState.compressionProfileCode()
        );
    }

    public CandidateState deleteRegionCandidate(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState,
            String regionCode
    ) {
        List<String> placedRegions = currentState.placedRegions().stream()
                .filter(placedRegion -> !placedRegion.equals(regionCode))
                .toList();
        ObjectState state = stateWithPlacementAndCompression(
            scenario,
            objectClass,
            currentState,
            placedRegions,
            currentState.compressionProfileCode()
        );
        return new CandidateState(
            CandidateOperation.DELETE_REGION,
            state,
            regionCode,
            currentState.compressionProfileCode()
        );
    }

    public CandidateState compressionCandidate(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState,
            String compressionProfileCode
    ) {
        ObjectState state = stateWithPlacementAndCompression(
                scenario,
                objectClass,
                currentState,
                currentState.placedRegions(),
                compressionProfileCode
        );
        return new CandidateState(
            CandidateOperation.CHANGE_COMPRESSION,
            state,
            null,
            compressionProfileCode
        );
    }

    public ObjectState withRouting(
        Scenario scenario,
        ObjectClassProfile objectClass,
        ObjectState state
    ) {
        return stateWithPlacementAndCompression(
                scenario,
                objectClass,
                state,
                state.placedRegions(),
                state.compressionProfileCode()
        );
    }

    private ObjectState stateWithPlacementAndCompression(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState sourceState,
            List<String> placedRegions,
            String compressionProfileCode
    ) {
        return new ObjectState(
                placedRegions,
                routeByRequestRegion(
                    scenario,
                    objectClass,
                    placedRegions
                ),
                compressionProfileCode,
                sourceState.consistencyMode() == null ? ConsistencyMode.ASYNC : sourceState.consistencyMode(),
                null
        );
    }

    private Map<String, String> routeByRequestRegion(
            Scenario scenario,
            ObjectClassProfile objectClass,
            List<String> placedRegions
    ) {
        if (placedRegions.isEmpty()) {
            return Map.of();
        }

        Map<String, String> routes = new LinkedHashMap<>();
        for (LoadProfile loadProfile : objectClass.loadProfiles()) {
            routes.put(
                loadProfile.regionCode(),
                nearestPlacedRegion(
                    scenario.networkLinks(),
                    loadProfile.regionCode(),
                    placedRegions
                )
            );
        }
        return Map.copyOf(routes);
    }

    private String nearestPlacedRegion(
        List<NetworkLink> networkLinks,
        String requestRegion,
        List<String> placedRegions
    ) {
        return placedRegions.stream()
                .min((left, right) -> Double.compare(
                        latencyMs(
                            networkLinks,
                            requestRegion,
                            left
                        ),
                        latencyMs(
                            networkLinks,
                            requestRegion,
                            right
                        )
                ))
                .orElse(placedRegions.getFirst());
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
                .orElse(Double.MAX_VALUE);
    }

    private void addCandidate(
        List<CandidateState> candidates,
        Set<StateKey> seen,
        CandidateState candidate
    ) {
        StateKey key = new StateKey(
            candidate.state().placedRegions(),
            candidate.state().compressionProfileCode()
        );
        if (seen.add(key)) {
            candidates.add(candidate);
        }
    }

    private record StateKey(
        List<String> placedRegions,
        String compressionProfileCode
    ) {

        private StateKey {
            placedRegions = List.copyOf(placedRegions);
            compressionProfileCode = Objects.requireNonNullElse(
                compressionProfileCode,
                "NONE"
            ).toUpperCase();
        }
    }
}
