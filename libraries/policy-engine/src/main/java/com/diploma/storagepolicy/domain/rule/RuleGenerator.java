package com.diploma.storagepolicy.domain.rule;

import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.ObjectState;
import com.diploma.storagepolicy.domain.model.PolicyRule;
import com.diploma.storagepolicy.domain.model.RuleAction;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class RuleGenerator {

    private static final String NONE_COMPRESSION = "NONE";

    public List<PolicyRule> generate(
            ObjectClassProfile objectClass,
            ObjectState currentState,
            ObjectState recommendedState
    ) {
        List<PolicyRule> rules = new ArrayList<>();
        double expectedGain = expectedGain(
            currentState,
            recommendedState
        );

        Set<String> currentRegions = new LinkedHashSet<>(currentState.placedRegions());
        Set<String> recommendedRegions = new LinkedHashSet<>(recommendedState.placedRegions());

        for (String regionCode : recommendedRegions) {
            if (!currentRegions.contains(regionCode)) {
                rules.add(new PolicyRule(
                        RuleAction.REPLICATE,
                        objectClass.name(),
                        regionCode,
                        recommendedState.compressionProfileCode(),
                        "region not present in current placement",
                        "Replica is expected to reduce total policy cost",
                        expectedGain
                ));
            }
        }

        for (String regionCode : currentRegions) {
            if (!recommendedRegions.contains(regionCode)) {
                rules.add(new PolicyRule(
                        RuleAction.DELETE,
                        objectClass.name(),
                        regionCode,
                        recommendedState.compressionProfileCode(),
                        "region is not present in recommended placement",
                        "Replica removal is expected to reduce total policy cost without violating constraints",
                        expectedGain
                ));
            }
        }

        if (!sameCompression(
            currentState.compressionProfileCode(),
            recommendedState.compressionProfileCode()
        )) {
            rules.add(new PolicyRule(
                    RuleAction.COMPRESS,
                    objectClass.name(),
                    null,
                    recommendedState.compressionProfileCode(),
                    "compression profile changed",
                    "Compression profile is expected to reduce total policy cost",
                    expectedGain
            ));
        }

        if (rules.isEmpty()) {
            rules.add(new PolicyRule(
                    RuleAction.KEEP,
                    objectClass.name(),
                    null,
                    recommendedState.compressionProfileCode(),
                    "recommended state matches current state",
                    "No policy change is required",
                    0
            ));
        }

        return List.copyOf(rules);
    }

    private double expectedGain(
        ObjectState currentState,
        ObjectState recommendedState
    ) {
        if (currentState.costBreakdown() == null || recommendedState.costBreakdown() == null) {
            return 0;
        }
        return currentState.costBreakdown().totalCost() - recommendedState.costBreakdown().totalCost();
    }

    private boolean sameCompression(
        String left,
        String right
    ) {
        return normalize(left).equals(normalize(right));
    }

    private String normalize(String code) {
        return code == null ? NONE_COMPRESSION : code.toUpperCase(Locale.ROOT);
    }
}
