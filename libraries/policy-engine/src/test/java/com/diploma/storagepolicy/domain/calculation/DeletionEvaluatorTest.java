package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.Scenario;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static com.diploma.storagepolicy.domain.TestFixtures.objectClass;
import static com.diploma.storagepolicy.domain.TestFixtures.parameters;
import static com.diploma.storagepolicy.domain.TestFixtures.scenario;
import static com.diploma.storagepolicy.domain.TestFixtures.standardCompressionProfiles;
import static com.diploma.storagepolicy.domain.TestFixtures.standardNetworkLinks;
import static com.diploma.storagepolicy.domain.TestFixtures.standardRegions;
import static com.diploma.storagepolicy.domain.TestFixtures.state;
import static org.assertj.core.api.Assertions.assertThat;

class DeletionEvaluatorTest {

    private final DeletionEvaluator evaluator = new DeletionEvaluator(new CostFunction(), new CandidateStateGenerator());

    @Test
    void doesNotDeleteIfMinReplicasWouldBeViolated() {
        ObjectClassProfile objectClass = objectClass(10, 2, 3, 500, List.of(
                new LoadProfile("EU", 100, null, null)
        ));
        Scenario scenario = scenario(
                parameters(0, 10, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestDeletion(scenario, objectClass, state(List.of("EU", "US"), "NONE"));

        assertThat(result).isEmpty();
    }

    @Test
    void doesNotDeleteIfSlaWouldBeViolated() {
        ObjectClassProfile objectClass = objectClass(10, 1, 3, 50, List.of(
                new LoadProfile("EU", 100, null, null),
                new LoadProfile("US", 100, null, null)
        ));
        Scenario scenario = scenario(
                parameters(1, 10, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestDeletion(scenario, objectClass, state(List.of("EU", "US"), "NONE"));

        assertThat(result).isEmpty();
    }

    @Test
    void deletesWhenCostImprovementExceedsThreshold() {
        ObjectClassProfile objectClass = objectClass(10, 1, 3, 500, List.of(
                new LoadProfile("EU", 100, null, null)
        ));
        Scenario scenario = scenario(
                parameters(1, 10, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestDeletion(scenario, objectClass, state(List.of("EU", "US"), "NONE"));

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().targetRegion()).isEqualTo("US");
        assertThat(result.orElseThrow().deltaCost()).isLessThan(-scenario.modelParameters().deleteReplicaThreshold());
        assertThat(result.orElseThrow().state().placedRegions()).containsExactly("EU");
    }
}
