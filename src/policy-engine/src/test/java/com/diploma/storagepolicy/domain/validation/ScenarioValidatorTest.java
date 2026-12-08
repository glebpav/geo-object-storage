package com.diploma.storagepolicy.domain.validation;

import com.diploma.storagepolicy.domain.model.BaselineType;
import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.DataType;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ModelParameters;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;
import com.diploma.storagepolicy.domain.model.ScenarioMeta;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScenarioValidatorTest {

    private final ScenarioValidator validator = new ScenarioValidator();

    @Test
    void rejectsEmptyRegions() {
        Scenario scenario = validScenario(
                List.of(),
                validNetworkLinks(),
                validObjectClasses(),
                validCompressionProfiles()
        );

        ValidationResult result = validator.validate(scenario);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors())
                .extracting(ValidationError::field)
                .contains("regions");
    }

    @Test
    void rejectsNegativeLatency() {
        Scenario scenario = validScenario(
                validRegions(),
                List.of(new NetworkLink("EU", "US", -1, 0.02)),
                validObjectClasses(),
                validCompressionProfiles()
        );

        ValidationResult result = validator.validate(scenario);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors())
                .extracting(ValidationError::field)
                .contains("networkLinks[0].latencyMs");
    }

    @Test
    void rejectsMinReplicasGreaterThanMaxReplicas() {
        ObjectClassProfile invalidObjectClass = new ObjectClassProfile(
                "HOT_MEDIA",
                DataType.MEDIA,
                5,
                1.2,
                3,
                2,
                5,
                100,
                0.99,
                List.of(new LoadProfile("EU", 100, null, null))
        );
        Scenario scenario = validScenario(
                validRegions(),
                validNetworkLinks(),
                List.of(invalidObjectClass),
                validCompressionProfiles()
        );

        ValidationResult result = validator.validate(scenario);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors())
                .extracting(ValidationError::field)
                .contains("objectClasses[0].minReplicas");
    }

    @Test
    void rejectsMissingNoneCompressionProfile() {
        Scenario scenario = validScenario(
                validRegions(),
                validNetworkLinks(),
                validObjectClasses(),
                List.of(new CompressionProfile("FAST", 1.3, 0.2, 0.05, 2, 1))
        );

        ValidationResult result = validator.validate(scenario);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors())
                .extracting(ValidationError::field)
                .contains("compressionProfiles");
    }

    @Test
    void rejectsUnknownRegionInNetworkLinks() {
        Scenario scenario = validScenario(
                validRegions(),
                List.of(new NetworkLink("EU", "MOON", 50, 0.5)),
                validObjectClasses(),
                validCompressionProfiles()
        );

        ValidationResult result = validator.validate(scenario);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors())
                .extracting(ValidationError::field)
                .contains("networkLinks[0].targetRegion");
    }

    private Scenario validScenario(
            List<Region> regions,
            List<NetworkLink> networkLinks,
            List<ObjectClassProfile> objectClasses,
            List<CompressionProfile> compressionProfiles
    ) {
        return new Scenario(
                new ScenarioMeta("Demo", "Demo scenario", "1"),
                regions,
                networkLinks,
                objectClasses,
                compressionProfiles,
                ModelParameters.defaults(),
                List.of(BaselineType.NO_REPLICATION, BaselineType.FULL_REPLICATION)
        );
    }

    private List<Region> validRegions() {
        return List.of(
                new Region("EU", "Europe", 1000, 0.03, 1.1, 0.999),
                new Region("US", "United States", 1500, 0.02, 1.0, 0.998)
        );
    }

    private List<NetworkLink> validNetworkLinks() {
        return List.of(
                new NetworkLink("EU", "EU", 0, 0),
                new NetworkLink("EU", "US", 90, 0.02),
                new NetworkLink("US", "EU", 90, 0.02),
                new NetworkLink("US", "US", 0, 0)
        );
    }

    private List<ObjectClassProfile> validObjectClasses() {
        return List.of(new ObjectClassProfile(
                "HOT_MEDIA",
                DataType.MEDIA,
                5,
                1.2,
                1,
                2,
                5,
                100,
                0.99,
                List.of(
                        new LoadProfile("EU", 100, null, null),
                        new LoadProfile("US", 50, null, null)
                )
        ));
    }

    private List<CompressionProfile> validCompressionProfiles() {
        return List.of(
                new CompressionProfile("NONE", 1, 0, 0, 0, 0),
                new CompressionProfile("FAST", 1.3, 0.2, 0.05, 2, 1)
        );
    }
}
