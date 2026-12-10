package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.Region;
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

class ReplicationEvaluatorTest {

    private final ReplicationEvaluator evaluator = new ReplicationEvaluator(new CostFunction(), new CandidateStateGenerator());

    @Test
    void recommendsAddingReplicaWhenGainExceedsThreshold() {
        ObjectClassProfile objectClass = objectClass(10, 1, 3, 500, List.of(
                new LoadProfile("US", 100, null, null)
        ));
        Scenario scenario = scenario(
                parameters(10, 0, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestAddition(scenario, objectClass, state(List.of("EU"), "NONE"));

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().targetRegion()).isEqualTo("US");
        assertThat(result.orElseThrow().deltaCost()).isLessThan(-scenario.modelParameters().addReplicaThreshold());
        assertThat(result.orElseThrow().state().placedRegions()).containsExactly("EU", "US");
    }

    @Test
    void doesNotRecommendWhenCapacityIsInsufficient() {
        ObjectClassProfile objectClass = objectClass(10, 1, 2, 500, List.of(
                new LoadProfile("US", 100, null, null)
        ));
        Scenario scenario = scenario(
                parameters(10, 0, 0, 0, 0.01, 0.01, 0.01, 1.2),
                List.of(
                        new Region("EU", "Europe", 1000, 1.0, 1.0, 0.99),
                        new Region("US", "United States", 5, 1.0, 1.0, 0.98)
                ),
                List.of(
                        new NetworkLink("EU", "EU", 0, 0),
                        new NetworkLink("EU", "US", 100, 0.02),
                        new NetworkLink("US", "EU", 100, 0.02),
                        new NetworkLink("US", "US", 0, 0)
                ),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestAddition(scenario, objectClass, state(List.of("EU"), "NONE"));

        assertThat(result).isEmpty();
    }

    @Test
    void doesNotRecommendWhenMaxReplicasReached() {
        ObjectClassProfile objectClass = objectClass(10, 1, 1, 500, List.of(
                new LoadProfile("US", 100, null, null)
        ));
        Scenario scenario = scenario(
                parameters(10, 0, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestAddition(scenario, objectClass, state(List.of("EU"), "NONE"));

        assertThat(result).isEmpty();
    }
}
