package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.Comparator;
import java.util.Optional;

public class DeletionEvaluator {

    private final CostFunction costFunction;
    private final CandidateStateGenerator candidateStateGenerator;

    public DeletionEvaluator(
        CostFunction costFunction,
        CandidateStateGenerator candidateStateGenerator
    ) {
        this.costFunction = costFunction;
        this.candidateStateGenerator = candidateStateGenerator;
    }

    public Optional<EvaluationResult> evaluateBestDeletion(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
        if (currentState.placedRegions().size() <= objectClass.minReplicas()) {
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

        return normalizedCurrent.placedRegions().stream()
                .filter(regionCode -> normalizedCurrent.placedRegions().size() - 1 >= objectClass.minReplicas())
                .map(regionCode -> evaluateDeletion(
                    scenario,
                    objectClass,
                    normalizedCurrent,
                    currentCost,
                    regionCode
                ))
                .filter(result -> result.state().costBreakdown().riskAdjustedLatencyMs() <= objectClass.latencySlaMs())
                .filter(result -> result.deltaCost() < -scenario.modelParameters().deleteReplicaThreshold())
                .min(Comparator.comparingDouble(EvaluationResult::deltaCost));
    }

    private EvaluationResult evaluateDeletion(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState,
            CostBreakdown currentCost,
            String regionCode
    ) {
        CandidateState candidate = candidateStateGenerator.deleteRegionCandidate(
            scenario,
            objectClass,
            currentState,
            regionCode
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
                regionCode,
                currentState.compressionProfileCode(),
                "Replica deletion reduces total cost by " + (-delta)
        );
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
