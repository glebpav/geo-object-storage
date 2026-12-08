package com.diploma.storagepolicy.domain.rule;

import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.PolicyRule;
import com.diploma.storagepolicy.domain.model.RuleAction;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.diploma.storagepolicy.domain.TestFixtures.objectClass;
import static com.diploma.storagepolicy.domain.TestFixtures.stateWithCost;
import static org.assertj.core.api.Assertions.assertThat;

class RuleGeneratorTest {

    private final RuleGenerator ruleGenerator = new RuleGenerator();
    private final ObjectClassProfile objectClass = objectClass(10, 1, 3, 500, List.of(
            new LoadProfile("EU", 10, null, null)
    ));

    @Test
    void generatesReplicateWhenRegionIsAdded() {
        List<PolicyRule> rules = ruleGenerator.generate(
                objectClass,
                stateWithCost(List.of("EU"), "NONE", 10),
                stateWithCost(List.of("EU", "US"), "NONE", 5)
        );

        assertThat(rules).hasSize(1);
        assertThat(rules.getFirst().action()).isEqualTo(RuleAction.REPLICATE);
        assertThat(rules.getFirst().targetRegion()).isEqualTo("US");
        assertThat(rules.getFirst().expectedGain()).isEqualTo(5);
    }

    @Test
    void generatesDeleteWhenRegionIsRemoved() {
        List<PolicyRule> rules = ruleGenerator.generate(
                objectClass,
                stateWithCost(List.of("EU", "US"), "NONE", 10),
                stateWithCost(List.of("EU"), "NONE", 4)
        );

        assertThat(rules).hasSize(1);
        assertThat(rules.getFirst().action()).isEqualTo(RuleAction.DELETE);
        assertThat(rules.getFirst().targetRegion()).isEqualTo("US");
        assertThat(rules.getFirst().expectedGain()).isEqualTo(6);
    }

    @Test
    void generatesCompressWhenCompressionChangesFromNone() {
        List<PolicyRule> rules = ruleGenerator.generate(
                objectClass,
                stateWithCost(List.of("EU"), "NONE", 10),
                stateWithCost(List.of("EU"), "BALANCED", 6)
        );

        assertThat(rules).hasSize(1);
        assertThat(rules.getFirst().action()).isEqualTo(RuleAction.COMPRESS);
        assertThat(rules.getFirst().targetCompressionProfile()).isEqualTo("BALANCED");
        assertThat(rules.getFirst().expectedGain()).isEqualTo(4);
    }

    @Test
    void generatesKeepWhenNoChangesAreRequired() {
        List<PolicyRule> rules = ruleGenerator.generate(
                objectClass,
                stateWithCost(List.of("EU"), "NONE", 10),
                stateWithCost(List.of("EU"), "NONE", 10)
        );

        assertThat(rules).hasSize(1);
        assertThat(rules.getFirst().action()).isEqualTo(RuleAction.KEEP);
        assertThat(rules.getFirst().expectedGain()).isZero();
    }
}
