package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Scenario;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.diploma.storagepolicy.domain.TestFixtures.objectClass;
import static com.diploma.storagepolicy.domain.TestFixtures.parameters;
import static com.diploma.storagepolicy.domain.TestFixtures.scenario;
import static com.diploma.storagepolicy.domain.TestFixtures.standardCompressionProfiles;
import static com.diploma.storagepolicy.domain.TestFixtures.standardNetworkLinks;
import static com.diploma.storagepolicy.domain.TestFixtures.standardRegions;
import static com.diploma.storagepolicy.domain.TestFixtures.state;
import static org.assertj.core.api.Assertions.assertThat;

class BaselineCalculatorTest {

    private final CostFunction costFunction = new CostFunction();
    private final CandidateStateGenerator generator = new CandidateStateGenerator();
    private final BaselineCalculator baselineCalculator = new BaselineCalculator(costFunction, generator);

    @Test
    void calculatesConfiguredBaselinesWithSameCostFunction() {
        ObjectClassProfile objectClass = objectClass(10, 1, 3, 500, List.of(
                new LoadProfile("EU", 10, null, null),
                new LoadProfile("US", 10, null, null)
        ));
        Scenario scenario = scenario(
                parameters(1, 1, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION, BaselineType.FULL_REPLICATION, BaselineType.STATIC_PLACEMENT)
        );
        ObjectState currentState = state(List.of("EU", "US"), "NONE");

        List<BaselineResult> results = baselineCalculator.calculate(scenario, objectClass, currentState);

        assertThat(results).extracting(BaselineResult::type)
                .containsExactly(BaselineType.NO_REPLICATION, BaselineType.FULL_REPLICATION, BaselineType.STATIC_PLACEMENT);

        BaselineResult fullReplication = results.stream()
                .filter(result -> result.type() == BaselineType.FULL_REPLICATION)
                .findFirst()
                .orElseThrow();
        CostBreakdown directCost = costFunction.evaluate(scenario, objectClass, fullReplication.state(), currentState);

        assertThat(fullReplication.state().placedRegions()).containsExactly("EU", "US", "ASIA");
        assertThat(fullReplication.totalCost()).isEqualTo(directCost.totalCost());
    }
}
