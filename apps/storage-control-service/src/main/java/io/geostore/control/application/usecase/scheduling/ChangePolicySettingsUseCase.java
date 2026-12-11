package io.geostore.control.application.usecase.scheduling;

import io.geostore.control.application.boundary.PolicySettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class ChangePolicySettingsUseCase {
    private final PolicySettings policySettings;

    public ChangePolicySettingsUseCase(PolicySettings policySettings) {
        this.policySettings = policySettings;
    }

    @Transactional
    public PolicySettings.Configuration execute(
        UUID actor,
        PolicySettings.Section section,
        PolicySettings.Change change
    ) {
        policySettings.requireAdministrator(actor);
        if (section == PolicySettings.Section.MODEL) validateModel(change.settings());
        else validate(change.settings());
        return policySettings.replace(
            actor,
            section,
            change
        );
    }

    private static void validateModel(JsonNode value) {
        if (value == null || !value.isObject() || !value.path("parameters").isObject()) invalid();
        for (String field :
                List.of(
                    "minHistoryObjectHours",
                    "latencySlaMs",
                    "availabilityRequirement"
                )) {
            if (!nonnegative(value.path(field))) invalid();
        }
        if (value.path("availabilityRequirement").asDouble() > 1) invalid();
        var p = value.path("parameters");
        for (String field :
                List.of(
                    "latencyWeight",
                    "storageWeight",
                    "networkWeight",
                    "syncWeight",
                    "cpuWeight",
                    "migrationWeight",
                    "availabilityWeight",
                    "budgetWeight",
                    "riskCoefficient",
                    "smoothingFactor",
                    "addReplicaThreshold",
                    "deleteReplicaThreshold",
                    "compressionChangeThreshold",
                    "minimumCompressionRatio",
                    "latencyBeta",
                    "storageBeta",
                    "networkBeta",
                    "syncBeta",
                    "cpuBeta",
                    "migrationBeta",
                    "hotK",
                    "hotThreshold"
                )) {
            if (!nonnegative(p.path(field))) invalid();
            if ((field.endsWith("Beta") || field.equals("minimumCompressionRatio"))
                    && p.path(field).asDouble() == 0) invalid();
        }
        if (p.path("smoothingFactor").asDouble() > 1) invalid();
        for (String field :
                List.of(
                    "robustLatencyEnabled",
                    "useAvailabilityPenalty",
                    "useBudgetPenalty"
                )) {
            if (!p.path(field).isBoolean()) invalid();
        }
        if (!p.path("budgetLimit").isNull() && !nonnegative(p.path("budgetLimit"))) invalid();
        if (p.path("useBudgetPenalty").asBoolean() && p.path("budgetLimit").isNull()) invalid();
    }

    private static boolean nonnegative(JsonNode node) {
        return node.isNumber() && Double.isFinite(node.asDouble()) && node.asDouble() >= 0;
    }

    private static void validate(JsonNode value) {
        if (value == null || !value.isObject() || !value.path("enabled").isArray()) invalid();
        Set<String> flags = new HashSet<>();
        for (var flag : value.get("enabled")) {
            if (!Set.of(
                "INTENSITY",
                "GEOGRAPHY",
                "IDLE",
                "PERIODIC",
                "ENVIRONMENT"
            )
                            .contains(flag.asString(""))
                    || !flags.add(flag.asString())) invalid();
        }
        integer(
            value,
            "windowSeconds",
            1,
            86_400
        );
        integer(
            value,
            "minimumReads",
            1,
            Integer.MAX_VALUE
        );
        integer(
            value,
            "consecutiveWindows",
            1,
            100
        );
        integer(
            value,
            "idleSeconds",
            1,
            31_536_000
        );
        integer(
            value,
            "minimumPauseSeconds",
            0,
            31_536_000
        );
        integer(
            value,
            "reviewSeconds",
            1,
            31_536_000
        );
        integer(
            value,
            "batchSize",
            1,
            1000
        );
        integer(
            value,
            "maxConcurrent",
            1,
            1000
        );
        for (String name :
                List.of(
                    "smoothingFactor",
                    "absoluteRatePerHour",
                    "relativeRate",
                    "shareDelta"
                )) {
            JsonNode number = value.path(name);
            double n = number.asDouble(Double.NaN);
            if (!number.isNumber()
                    || !Double.isFinite(n)
                    || n < 0
                    || ((name.equals("smoothingFactor") || name.equals("shareDelta")) && n > 1))
                invalid();
        }
    }

    private static void integer(
        JsonNode value,
        String field,
        long low,
        long high
    ) {
        var number = value.path(field);
        if (!number.isIntegralNumber()
                || !number.canConvertToLong()
                || number.asLong() < low
                || number.asLong() > high) invalid();
    }

    private static void invalid() {
        throw new PolicySettings.Invalid();
    }
}
