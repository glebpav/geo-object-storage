package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.CompressionProfile;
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

class CompressionEvaluatorTest {

    private final CompressionEvaluator evaluator = new CompressionEvaluator(new CostFunction(), new CandidateStateGenerator());

    @Test
    void selectsNoneForHotObjectWithHighHeavyCompressionPenalty() {
        ObjectClassProfile objectClass = objectClass(100, 1, 3, 500, List.of(
                new LoadProfile("EU", 1000, null, null)
        ));
        Scenario scenario = scenario(
                parameters(0, 0.1, 100, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                List.of(
                        new CompressionProfile("NONE", 1, 0, 0, 0, 0),
                        new CompressionProfile("STRONG", 3.0, 0.3, 0.04, 6, 4)
                ),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestCompression(scenario, objectClass, state(List.of("EU"), "STRONG"));

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().targetCompressionProfile()).isEqualTo("NONE");
        assertThat(result.orElseThrow().state().compressionProfileCode()).isEqualTo("NONE");
    }

    @Test
    void selectsBalancedOrStrongForColdCompressibleObject() {
        ObjectClassProfile objectClass = objectClass(100, 1, 3, 500, List.of(
                new LoadProfile("EU", 1, null, null)
        ));
        Scenario scenario = scenario(
                parameters(0, 10, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                standardCompressionProfiles(),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestCompression(scenario, objectClass, state(List.of("EU"), "NONE"));

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().targetCompressionProfile()).isIn("BALANCED", "STRONG");
    }

    @Test
    void ignoresCompressionProfilesBelowMinimumRatio() {
        ObjectClassProfile objectClass = objectClass(1000, 1, 3, 500, List.of(
                new LoadProfile("EU", 1, null, null)
        ));
        Scenario scenario = scenario(
                parameters(0, 10, 0, 0, 0.01, 0.01, 0.01, 1.2),
                standardRegions(),
                standardNetworkLinks(),
                List.of(objectClass),
                List.of(
                        new CompressionProfile("NONE", 1, 0, 0, 0, 0),
                        new CompressionProfile("FAST", 1.1, 0, 0, 0, 0)
                ),
                List.of(BaselineType.NO_REPLICATION)
        );

        Optional<EvaluationResult> result = evaluator.evaluateBestCompression(scenario, objectClass, state(List.of("EU"), "NONE"));

        assertThat(result).isEmpty();
    }
}
