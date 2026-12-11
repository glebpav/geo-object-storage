package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.Comparator;
import java.util.Optional;

public class ReplicationEvaluator {

    private static final CompressionProfile NONE_COMPRESSION = new CompressionProfile(
        "NONE",
        1.0,
        0,
        0,
        0,
        0
    );

    private final CostFunction costFunction;
    private final CandidateStateGenerator candidateStateGenerator;

    public ReplicationEvaluator(
        CostFunction costFunction,
        CandidateStateGenerator candidateStateGenerator
    ) {
        this.costFunction = costFunction;
        this.candidateStateGenerator = candidateStateGenerator;
    }

    public Optional<EvaluationResult> evaluateBestAddition(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
        if (currentState.placedRegions().size() >= objectClass.maxReplicas()) {
            return Optional.empty();
        }

        ObjectState normalizedCurrent = candidateStateGenerator.withRouting(
            scenario,
            objectClass,
            currentState
        );
        CostBreakdown currentCost = costFunction.evaluate(
            scenario,
            objectClass,
            normalizedCurrent,
            normalizedCurrent
        );

        return scenario.regions().stream()
                .filter(region -> !normalizedCurrent.placedRegions().contains(region.code()))
                .filter(region -> hasCapacity(
                    region,
                    objectClass,
                    scenario,
                    normalizedCurrent.compressionProfileCode()
                ))
                .map(region -> evaluateAddition(
                    scenario,
                    objectClass,
                    normalizedCurrent,
                    currentCost,
                    region
                ))
                .filter(result -> result.deltaCost() < -scenario.modelParameters().addReplicaThreshold())
                .min(Comparator.comparingDouble(EvaluationResult::deltaCost));
    }

    private EvaluationResult evaluateAddition(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState,
            CostBreakdown currentCost,
            Region region
    ) {
        CandidateState candidate = candidateStateGenerator.addRegionCandidate(
            scenario,
            objectClass,
            currentState,
            region.code()
        );
        CostBreakdown candidateCost = costFunction.evaluate(
            scenario,
            objectClass,
            candidate.state(),
            currentState
        );
        ObjectState evaluatedState = stateWithCost(
            candidate.state(),
            candidateCost
        );
        double delta = candidateCost.totalCost() - currentCost.totalCost();
        return new EvaluationResult(
                evaluatedState,
                currentCost.totalCost(),
                candidateCost.totalCost(),
                delta,
                region.code(),
                currentState.compressionProfileCode(),
                "Replica reduces total cost by " + (-delta)
        );
    }

    private boolean hasCapacity(
            Region region,
            ObjectClassProfile objectClass,
            Scenario scenario,
            String compressionProfileCode
    ) {
        CompressionProfile compressionProfile = costFunction.findCompressionProfile(
            scenario,
            compressionProfileCode
        )
                .orElse(NONE_COMPRESSION);
        double effectiveSizeGb = costFunction.effectiveSizeGb(
            objectClass,
            compressionProfile
        );
        return region.capacityGb() >= effectiveSizeGb;
    }

    private ObjectState stateWithCost(
        ObjectState state,
        CostBreakdown costBreakdown
    ) {
        return new ObjectState(
                state.placedRegions(),
                state.routeByRequestRegion(),
                state.compressionProfileCode(),
                state.consistencyMode(),
                costBreakdown
        );
    }
}
