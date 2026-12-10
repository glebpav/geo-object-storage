package com.diploma.storagepolicy.domain;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.ConsistencyMode;
import com.diploma.storagepolicy.domain.model.CostBreakdown;
import com.diploma.storagepolicy.domain.model.DataType;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ModelParameters;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;
import com.diploma.storagepolicy.domain.model.ScenarioMeta;

import java.util.List;
import java.util.Map;

public final class TestFixtures {

    private TestFixtures() {
    }

    public static Scenario scenario(
            ModelParameters parameters,
            List<Region> regions,
            List<NetworkLink> networkLinks,
            List<ObjectClassProfile> objectClasses,
            List<CompressionProfile> compressionProfiles,
            List<BaselineType> baselines
    ) {
        return new Scenario(
                new ScenarioMeta("Test", "Test scenario", "1"),
                regions,
                networkLinks,
                objectClasses,
                compressionProfiles,
                parameters,
                baselines
        );
    }

    public static ModelParameters parameters(
            double latencyWeight,
            double storageWeight,
            double cpuWeight,
            double migrationWeight,
            double addReplicaThreshold,
            double deleteReplicaThreshold,
            double compressionChangeThreshold,
            double minimumCompressionRatio
    ) {
        return new ModelParameters(
                latencyWeight,
                storageWeight,
                0,
                0,
                cpuWeight,
                migrationWeight,
                0,
                0,
                1,
                0,
                addReplicaThreshold,
                deleteReplicaThreshold,
                compressionChangeThreshold,
                minimumCompressionRatio,
                100,
                10,
                10,
                10,
                10,
                10,
                true,
                false,
                false,
                null,
                0.05,
                100
        );
    }

    public static List<Region> standardRegions() {
        return List.of(
                new Region("EU", "Europe", 1000, 1.0, 1.0, 0.99),
                new Region("US", "United States", 1000, 1.0, 1.0, 0.98),
                new Region("ASIA", "Asia", 1000, 1.0, 1.0, 0.97)
        );
    }

    public static List<NetworkLink> standardNetworkLinks() {
        return List.of(
                new NetworkLink("EU", "EU", 0, 0),
                new NetworkLink("EU", "US", 100, 0.02),
                new NetworkLink("EU", "ASIA", 200, 0.04),
                new NetworkLink("US", "EU", 100, 0.02),
                new NetworkLink("US", "US", 0, 0),
                new NetworkLink("US", "ASIA", 150, 0.03),
                new NetworkLink("ASIA", "EU", 200, 0.04),
                new NetworkLink("ASIA", "US", 150, 0.03),
                new NetworkLink("ASIA", "ASIA", 0, 0)
        );
    }

    public static List<CompressionProfile> standardCompressionProfiles() {
        return List.of(
                new CompressionProfile("NONE", 1, 0, 0, 0, 0),
                new CompressionProfile("FAST", 1.1, 0.1, 0.02, 2, 1),
                new CompressionProfile("BALANCED", 2.0, 0.2, 0.03, 4, 2),
                new CompressionProfile("STRONG", 3.0, 0.3, 0.04, 6, 4)
        );
    }

    public static ObjectClassProfile objectClass(
            double sizeGb,
            int minReplicas,
            int maxReplicas,
            double latencySlaMs,
            List<LoadProfile> loadProfiles
    ) {
        return new ObjectClassProfile(
                "DOCUMENT",
                DataType.DOCUMENT,
                sizeGb,
                3,
                minReplicas,
                maxReplicas,
                1,
                latencySlaMs,
                0.9,
                loadProfiles
        );
    }

    public static ObjectState state(List<String> placedRegions, String compressionProfileCode) {
        return new ObjectState(
                placedRegions,
                Map.of(),
                compressionProfileCode,
                ConsistencyMode.ASYNC,
                null
        );
    }

    public static ObjectState stateWithCost(List<String> placedRegions, String compressionProfileCode, double totalCost) {
        return new ObjectState(
                placedRegions,
                Map.of(),
                compressionProfileCode,
                ConsistencyMode.ASYNC,
                costBreakdown(totalCost)
        );
    }

    public static CostBreakdown costBreakdown(double totalCost) {
        return new CostBreakdown(
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                totalCost
        );
    }
}
