package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.Arrays;
import java.util.List;

public class BaselineCalculator {

    private final CostFunction costFunction;
    private final CandidateStateGenerator candidateStateGenerator;

    public BaselineCalculator(
        CostFunction costFunction,
        CandidateStateGenerator candidateStateGenerator
    ) {
        this.costFunction = costFunction;
        this.candidateStateGenerator = candidateStateGenerator;
    }

    public List<BaselineResult> calculate(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
        List<BaselineType> baselineTypes = scenario.baselines().isEmpty()
                ? Arrays.asList(BaselineType.values())
                : scenario.baselines();

        return baselineTypes.stream()
                .map(type -> calculateBaseline(
                    type,
                    scenario,
                    objectClass,
                    currentState
                ))
                .toList();
    }

    public BaselineResult calculateBaseline(
            BaselineType type,
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
        ObjectState state = switch (type) {
            case NO_REPLICATION -> noReplicationState(
                scenario,
                objectClass,
                currentState
            );
            case FULL_REPLICATION -> fullReplicationState(
                scenario,
                objectClass,
                currentState
            );
            case STATIC_PLACEMENT -> candidateStateGenerator.withRouting(
                scenario,
                objectClass,
                currentState
            );
        };
        CostBreakdown costBreakdown = costFunction.evaluate(
            scenario,
            objectClass,
            state,
            currentState
        );
        ObjectState evaluatedState = new ObjectState(
                state.placedRegions(),
                state.routeByRequestRegion(),
                state.compressionProfileCode(),
                state.consistencyMode(),
                costBreakdown
        );
        return new BaselineResult(
            type,
            evaluatedState,
            costBreakdown.totalCost()
        );
    }

    private ObjectState noReplicationState(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
        String primaryRegion = !currentState.placedRegions().isEmpty()
                ? currentState.placedRegions().getFirst()
                : scenario.regions().stream().findFirst().map(Region::code).orElse(null);
        ObjectState baselineState = new ObjectState(
                primaryRegion == null ? List.of() : List.of(primaryRegion),
                currentState.routeByRequestRegion(),
                currentState.compressionProfileCode(),
                currentState.consistencyMode(),
                null
        );
        return candidateStateGenerator.withRouting(
            scenario,
            objectClass,
            baselineState
        );
    }

    private ObjectState fullReplicationState(
            Scenario scenario,
            ObjectClassProfile objectClass,
            ObjectState currentState
    ) {
        ObjectState baselineState = new ObjectState(
                scenario.regions().stream().map(Region::code).toList(),
                currentState.routeByRequestRegion(),
                currentState.compressionProfileCode(),
                currentState.consistencyMode(),
                null
        );
        return candidateStateGenerator.withRouting(
            scenario,
            objectClass,
            baselineState
        );
    }
}
