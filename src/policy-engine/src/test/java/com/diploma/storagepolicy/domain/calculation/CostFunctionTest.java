package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.ConsistencyMode;
import com.diploma.storagepolicy.domain.model.DataType;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ModelParameters;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;
import com.diploma.storagepolicy.domain.model.ScenarioMeta;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CostFunctionTest {

    private final CostFunction costFunction = new CostFunction();

    @Test
    void effectiveSizeWithNoneEqualsOriginalSize() {
        ObjectClassProfile objectClass = objectClass();
        CompressionProfile none = new CompressionProfile("NONE", 1, 0, 0, 0, 0);

        double effectiveSize = costFunction.effectiveSizeGb(objectClass, none);

        assertThat(effectiveSize).isEqualTo(10);
    }

    @Test
    void effectiveSizeWithRatioTwoEqualsSizeDividedByTwo() {
        ObjectClassProfile objectClass = objectClass();
        CompressionProfile balanced = new CompressionProfile("BALANCED", 2, 0.6, 0.15, 6, 2);

        double effectiveSize = costFunction.effectiveSizeGb(objectClass, balanced);

        assertThat(effectiveSize).isEqualTo(5);
    }

    @Test
    void storageCostGrowsWithReplicaCount() {
        Scenario scenario = scenario();
        ObjectClassProfile objectClass = objectClass();
        CompressionProfile none = new CompressionProfile("NONE", 1, 0, 0, 0, 0);
        Map<String, Region> regions = costFunction.mapRegions(scenario.regions());
        ObjectState oneReplica = state(List.of("EU"));
        ObjectState twoReplicas = state(List.of("EU", "US"));

        double oneReplicaCost = costFunction.storageCost(objectClass, none, oneReplica, regions);
        double twoReplicaCost = costFunction.storageCost(objectClass, none, twoReplicas, regions);

        assertThat(twoReplicaCost).isGreaterThan(oneReplicaCost);
    }

    @Test
    void robustLatencyIsGreaterThanMeanWhenDeviationIsPositive() {
        Scenario scenario = scenario();
        ObjectClassProfile objectClass = objectClass();
        ObjectState state = state(List.of("EU"));

        double meanLatency = costFunction.meanLatencyMs(scenario, objectClass, state);
        double deviation = costFunction.latencyDeviationMs(scenario, objectClass, state, meanLatency);
        double robustLatency = costFunction.riskAdjustedLatencyMs(meanLatency, deviation, scenario.modelParameters());

        assertThat(deviation).isGreaterThan(0);
        assertThat(robustLatency).isGreaterThan(meanLatency);
    }

    @Test
    void availabilityIncreasesWithAdditionalIndependentReplica() {
        Scenario scenario = scenario();
        Map<String, Region> regions = costFunction.mapRegions(scenario.regions());
        ObjectState oneReplica = state(List.of("EU"));
        ObjectState twoReplicas = state(List.of("EU", "US"));

        double oneReplicaAvailability = costFunction.availability(oneReplica, regions);
        double twoReplicaAvailability = costFunction.availability(twoReplicas, regions);

        assertThat(twoReplicaAvailability).isGreaterThan(oneReplicaAvailability);
    }

    private Scenario scenario() {
        return new Scenario(
                new ScenarioMeta("Demo", "Demo scenario", "1"),
                List.of(
                        new Region("EU", "Europe", 1000, 0.03, 1.1, 0.90),
                        new Region("US", "United States", 1500, 0.02, 1.0, 0.80)
                ),
                List.of(
                        new NetworkLink("EU", "EU", 0, 0),
                        new NetworkLink("EU", "US", 100, 0.02),
                        new NetworkLink("US", "EU", 100, 0.02),
                        new NetworkLink("US", "US", 0, 0)
                ),
                List.of(objectClass()),
                List.of(
                        new CompressionProfile("NONE", 1, 0, 0, 0, 0),
                        new CompressionProfile("BALANCED", 2, 0.6, 0.15, 6, 2)
                ),
                ModelParameters.defaults(),
                List.of(BaselineType.NO_REPLICATION)
        );
    }

    private ObjectClassProfile objectClass() {
        return new ObjectClassProfile(
                "DOCUMENT",
                DataType.DOCUMENT,
                10,
                2,
                1,
                2,
                1,
                120,
                0.90,
                List.of(
                        new LoadProfile("EU", 10, null, null),
                        new LoadProfile("US", 10, null, null)
                )
        );
    }

    private ObjectState state(List<String> placedRegions) {
        return new ObjectState(
                placedRegions,
                Map.of(),
                "NONE",
                ConsistencyMode.ASYNC,
                null
        );
    }
}
