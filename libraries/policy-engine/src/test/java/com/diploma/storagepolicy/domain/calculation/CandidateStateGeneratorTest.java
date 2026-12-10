package com.diploma.storagepolicy.domain.calculation;

import com.diploma.storagepolicy.domain.model.BaselineType;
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

class CandidateStateGeneratorTest {

    private final CandidateStateGenerator generator = new CandidateStateGenerator();

    @Test
    void generatesCurrentAddDeleteAndCompressionChangeCandidates() {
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
                List.of(BaselineType.NO_REPLICATION)
        );
        ObjectState currentState = state(List.of("EU"), "NONE");

        List<CandidateState> candidates = generator.generate(scenario, objectClass, currentState);

        assertThat(candidates).extracting(CandidateState::operation)
                .contains(
                        CandidateOperation.CURRENT,
                        CandidateOperation.ADD_REGION,
                        CandidateOperation.DELETE_REGION,
                        CandidateOperation.CHANGE_COMPRESSION
                );
        assertThat(candidates)
                .anySatisfy(candidate -> {
                    assertThat(candidate.operation()).isEqualTo(CandidateOperation.ADD_REGION);
                    assertThat(candidate.targetRegion()).isEqualTo("US");
                    assertThat(candidate.state().placedRegions()).containsExactly("EU", "US");
                    assertThat(candidate.state().routeByRequestRegion()).containsEntry("US", "US");
                });
        assertThat(candidates)
                .anySatisfy(candidate -> {
                    assertThat(candidate.operation()).isEqualTo(CandidateOperation.CHANGE_COMPRESSION);
                    assertThat(candidate.targetCompressionProfile()).isEqualTo("BALANCED");
                    assertThat(candidate.state().compressionProfileCode()).isEqualTo("BALANCED");
                });
    }
}
