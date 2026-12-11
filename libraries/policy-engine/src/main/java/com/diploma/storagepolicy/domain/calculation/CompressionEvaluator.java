package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;

public class CompressionEvaluator {

    private static final String NONE_COMPRESSION = "NONE";

    private final CostFunction costFunction;
    private final CandidateStateGenerator candidateStateGenerator;

    public CompressionEvaluator(
        CostFunction costFunction,
        CandidateStateGenerator candidateStateGenerator
    ) {
        this.costFunction = costFunction;
        this.candidateStateGenerator = candidateStateGenerator;
    }

    public Optional<EvaluationResult> evaluateBestCompression(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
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

        Optional<EvaluationResult> best = scenario.compressionProfiles().stream()
                .filter(profile -> isAllowedProfile(
                    profile,
                    scenario
                ))
                .map(profile -> evaluateCompression(
                    scenario,
                    objectClass,
                    normalizedCurrent,
                    currentCost,
                    profile
                ))
                .min(Comparator.comparingDouble(EvaluationResult::candidateCost));

        return best
                .filter(result -> !sameCompression(
                    result.targetCompressionProfile(),
                    normalizedCurrent.compressionProfileCode()
                ))
                .filter(result -> result.candidateCost() + scenario.modelParameters().compressionChangeThreshold() < currentCost.totalCost());
    }

    private boolean isAllowedProfile(
        CompressionProfile profile,
        Scenario scenario
    ) {
        return profile.code().equalsIgnoreCase(NONE_COMPRESSION)
                || profile.ratio() >= scenario.modelParameters().minimumCompressionRatio();
    }

    private EvaluationResult evaluateCompression(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState,
            CostBreakdown currentCost,
            CompressionProfile profile
    ) {
        CandidateState candidate = candidateStateGenerator.compressionCandidate(
            scenario,
            objectClass,
            currentState,
            profile.code()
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
                null,
                profile.code(),
                "Compression change reduces total cost by " + (-delta)
        );
    }

    private boolean sameCompression(
        String left,
        String right
    ) {
        return normalize(left).equals(normalize(right));
    }

    private String normalize(String code) {
        return code == null ? NONE_COMPRESSION : code.toUpperCase(Locale.ROOT);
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
