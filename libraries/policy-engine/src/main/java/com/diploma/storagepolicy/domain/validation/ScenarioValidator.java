package com.diploma.storagepolicy.domain.validation;

import com.diploma.storagepolicy.domain.model.CompressionProfile;
import com.diploma.storagepolicy.domain.model.LoadProfile;
import com.diploma.storagepolicy.domain.model.ModelParameters;
import com.diploma.storagepolicy.domain.model.NetworkLink;
import com.diploma.storagepolicy.domain.model.ObjectClassProfile;
import com.diploma.storagepolicy.domain.model.Region;
import com.diploma.storagepolicy.domain.model.Scenario;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class ScenarioValidator {

    public ValidationResult validate(Scenario scenario) {
        List<ValidationError> errors = new ArrayList<>();

        if (scenario == null) {
            errors.add(new ValidationError(
                "scenario",
                "Scenario must not be null"
            ));
            return new ValidationResult(errors);
        }

        Set<String> regionCodes = validateRegions(
            scenario.regions(),
            errors
        );
        validateNetworkLinks(
            scenario.networkLinks(),
            regionCodes,
            errors
        );
        validateObjectClasses(
            scenario.objectClasses(),
            regionCodes,
            errors
        );
        validateCompressionProfiles(
            scenario.compressionProfiles(),
            errors
        );
        validateModelParameters(
            scenario.modelParameters(),
            errors
        );

        return new ValidationResult(errors);
    }

    private Set<String> validateRegions(
        List<Region> regions,
        List<ValidationError> errors
    ) {
        Set<String> regionCodes = new HashSet<>();
        if (regions.isEmpty()) {
            errors.add(new ValidationError(
                "regions",
                "At least one region is required"
            ));
            return regionCodes;
        }

        for (int index = 0; index < regions.size(); index++) {
            Region region = regions.get(index);
            String prefix = "regions[" + index + "]";
            if (isBlank(region.code())) {
                errors.add(new ValidationError(
                    prefix + ".code",
                    "Region code is required"
                ));
            } else if (!regionCodes.add(region.code())) {
                errors.add(new ValidationError(
                    prefix + ".code",
                    "Region code must be unique"
                ));
            }
            if (region.capacityGb() < 0) {
                errors.add(new ValidationError(
                    prefix + ".capacityGb",
                    "Capacity must be non-negative"
                ));
            }
            if (region.storageCostPerGb() < 0) {
                errors.add(new ValidationError(
                    prefix + ".storageCostPerGb",
                    "Storage cost must be non-negative"
                ));
            }
            if (region.cpuCostUnit() < 0) {
                errors.add(new ValidationError(
                    prefix + ".cpuCostUnit",
                    "CPU cost unit must be non-negative"
                ));
            }
            if (region.availability() < 0 || region.availability() > 1) {
                errors.add(new ValidationError(
                    prefix + ".availability",
                    "Availability must be between 0 and 1"
                ));
            }
        }
        return regionCodes;
    }

    private void validateNetworkLinks(
        List<NetworkLink> networkLinks,
        Set<String> regionCodes,
        List<ValidationError> errors
    ) {
        for (int index = 0; index < networkLinks.size(); index++) {
            NetworkLink link = networkLinks.get(index);
            String prefix = "networkLinks[" + index + "]";
            if (!regionCodes.contains(link.sourceRegion())) {
                errors.add(new ValidationError(
                    prefix + ".sourceRegion",
                    "Source region is unknown"
                ));
            }
            if (!regionCodes.contains(link.targetRegion())) {
                errors.add(new ValidationError(
                    prefix + ".targetRegion",
                    "Target region is unknown"
                ));
            }
            if (link.latencyMs() < 0) {
                errors.add(new ValidationError(
                    prefix + ".latencyMs",
                    "Latency must be non-negative"
                ));
            }
            if (link.transferCostPerGb() < 0) {
                errors.add(new ValidationError(
                    prefix + ".transferCostPerGb",
                    "Transfer cost must be non-negative"
                ));
            }
        }
    }

    private void validateObjectClasses(
            List<ObjectClassProfile> objectClasses,
            Set<String> regionCodes,
            List<ValidationError> errors
    ) {
        Set<String> names = new HashSet<>();
        for (int index = 0; index < objectClasses.size(); index++) {
            ObjectClassProfile objectClass = objectClasses.get(index);
            String prefix = "objectClasses[" + index + "]";
            if (isBlank(objectClass.name())) {
                errors.add(new ValidationError(
                    prefix + ".name",
                    "Object class name is required"
                ));
            } else if (!names.add(objectClass.name())) {
                errors.add(new ValidationError(
                    prefix + ".name",
                    "Object class name must be unique"
                ));
            }
            if (objectClass.sizeGb() <= 0) {
                errors.add(new ValidationError(
                    prefix + ".sizeGb",
                    "Object class size must be positive"
                ));
            }
            if (objectClass.compressibility() <= 0) {
                errors.add(new ValidationError(
                    prefix + ".compressibility",
                    "Compressibility must be positive"
                ));
            }
            if (objectClass.minReplicas() < 0) {
                errors.add(new ValidationError(
                    prefix + ".minReplicas",
                    "Minimum replicas must be non-negative"
                ));
            }
            if (objectClass.maxReplicas() < 0) {
                errors.add(new ValidationError(
                    prefix + ".maxReplicas",
                    "Maximum replicas must be non-negative"
                ));
            }
            if (objectClass.minReplicas() > objectClass.maxReplicas()) {
                errors.add(new ValidationError(
                    prefix + ".minReplicas",
                    "Minimum replicas cannot be greater than maximum replicas"
                ));
            }
            if (objectClass.writeRate() < 0) {
                errors.add(new ValidationError(
                    prefix + ".writeRate",
                    "Write rate must be non-negative"
                ));
            }
            if (objectClass.latencySlaMs() <= 0) {
                errors.add(new ValidationError(
                    prefix + ".latencySlaMs",
                    "Latency SLA must be positive"
                ));
            }
            if (objectClass.availabilityRequirement() < 0 || objectClass.availabilityRequirement() > 1) {
                errors.add(new ValidationError(
                    prefix + ".availabilityRequirement",
                    "Availability requirement must be between 0 and 1"
                ));
            }
            validateLoadProfiles(
                objectClass.loadProfiles(),
                regionCodes,
                errors,
                prefix
            );
        }
    }

    private void validateLoadProfiles(
            List<LoadProfile> loadProfiles,
            Set<String> regionCodes,
            List<ValidationError> errors,
            String objectClassPrefix
    ) {
        Set<String> loadRegions = new HashSet<>();
        for (int index = 0; index < loadProfiles.size(); index++) {
            LoadProfile loadProfile = loadProfiles.get(index);
            String prefix = objectClassPrefix + ".loadProfiles[" + index + "]";
            if (!regionCodes.contains(loadProfile.regionCode())) {
                errors.add(new ValidationError(
                    prefix + ".regionCode",
                    "Load profile region is unknown"
                ));
            } else if (!loadRegions.add(loadProfile.regionCode())) {
                errors.add(new ValidationError(
                    prefix + ".regionCode",
                    "Load profile region must be unique per object class"
                ));
            }
            if (loadProfile.readRate() < 0) {
                errors.add(new ValidationError(
                    prefix + ".readRate",
                    "Read rate must be non-negative"
                ));
            }
            if (loadProfile.currentReadRate() != null && loadProfile.currentReadRate() < 0) {
                errors.add(new ValidationError(
                    prefix + ".currentReadRate",
                    "Current read rate must be non-negative"
                ));
            }
            if (loadProfile.previousSmoothedReadRate() != null && loadProfile.previousSmoothedReadRate() < 0) {
                errors.add(new ValidationError(
                    prefix + ".previousSmoothedReadRate",
                    "Previous smoothed read rate must be non-negative"
                ));
            }
        }
    }

    private void validateCompressionProfiles(
        List<CompressionProfile> compressionProfiles,
        List<ValidationError> errors
    ) {
        Set<String> codes = new HashSet<>();
        boolean hasNone = false;
        for (int index = 0; index < compressionProfiles.size(); index++) {
            CompressionProfile profile = compressionProfiles.get(index);
            String prefix = "compressionProfiles[" + index + "]";
            if (isBlank(profile.code())) {
                errors.add(new ValidationError(
                    prefix + ".code",
                    "Compression profile code is required"
                ));
            } else {
                String normalizedCode = profile.code().toUpperCase(Locale.ROOT);
                hasNone = hasNone || "NONE".equals(normalizedCode);
                if (!codes.add(normalizedCode)) {
                    errors.add(new ValidationError(
                        prefix + ".code",
                        "Compression profile code must be unique"
                    ));
                }
            }
            if (profile.ratio() <= 0) {
                errors.add(new ValidationError(
                    prefix + ".ratio",
                    "Compression ratio must be positive"
                ));
            }
            if (profile.compressionCpuCost() < 0) {
                errors.add(new ValidationError(
                    prefix + ".compressionCpuCost",
                    "Compression CPU cost must be non-negative"
                ));
            }
            if (profile.decompressionCpuCost() < 0) {
                errors.add(new ValidationError(
                    prefix + ".decompressionCpuCost",
                    "Decompression CPU cost must be non-negative"
                ));
            }
            if (profile.decompressionLatencyMs() < 0) {
                errors.add(new ValidationError(
                    prefix + ".decompressionLatencyMs",
                    "Decompression latency must be non-negative"
                ));
            }
            if (profile.complexity() < 0) {
                errors.add(new ValidationError(
                    prefix + ".complexity",
                    "Compression complexity must be non-negative"
                ));
            }
        }
        if (!hasNone) {
            errors.add(new ValidationError(
                "compressionProfiles",
                "NONE compression profile is required"
            ));
        }
    }

    private void validateModelParameters(
        ModelParameters parameters,
        List<ValidationError> errors
    ) {
        if (parameters == null) {
            return;
        }
        validateNonNegative(
            "modelParameters.latencyWeight",
            parameters.latencyWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.storageWeight",
            parameters.storageWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.networkWeight",
            parameters.networkWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.syncWeight",
            parameters.syncWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.cpuWeight",
            parameters.cpuWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.migrationWeight",
            parameters.migrationWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.availabilityWeight",
            parameters.availabilityWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.budgetWeight",
            parameters.budgetWeight(),
            errors
        );
        validateNonNegative(
            "modelParameters.riskCoefficient",
            parameters.riskCoefficient(),
            errors
        );
        if (parameters.smoothingFactor() < 0 || parameters.smoothingFactor() > 1) {
            errors.add(new ValidationError(
                "modelParameters.smoothingFactor",
                "Smoothing factor must be between 0 and 1"
            ));
        }
        validateNonNegative(
            "modelParameters.addReplicaThreshold",
            parameters.addReplicaThreshold(),
            errors
        );
        validateNonNegative(
            "modelParameters.deleteReplicaThreshold",
            parameters.deleteReplicaThreshold(),
            errors
        );
        validateNonNegative(
            "modelParameters.compressionChangeThreshold",
            parameters.compressionChangeThreshold(),
            errors
        );
        validateNonNegative(
            "modelParameters.minimumCompressionRatio",
            parameters.minimumCompressionRatio(),
            errors
        );
        validatePositive(
            "modelParameters.latencyBeta",
            parameters.latencyBeta(),
            errors
        );
        validatePositive(
            "modelParameters.storageBeta",
            parameters.storageBeta(),
            errors
        );
        validatePositive(
            "modelParameters.networkBeta",
            parameters.networkBeta(),
            errors
        );
        validatePositive(
            "modelParameters.syncBeta",
            parameters.syncBeta(),
            errors
        );
        validatePositive(
            "modelParameters.cpuBeta",
            parameters.cpuBeta(),
            errors
        );
        validatePositive(
            "modelParameters.migrationBeta",
            parameters.migrationBeta(),
            errors
        );
        if (parameters.budgetLimit() != null && parameters.budgetLimit() < 0) {
            errors.add(new ValidationError(
                "modelParameters.budgetLimit",
                "Budget limit must be non-negative"
            ));
        }
        validateNonNegative(
            "modelParameters.hotK",
            parameters.hotK(),
            errors
        );
        validateNonNegative(
            "modelParameters.hotThreshold",
            parameters.hotThreshold(),
            errors
        );
    }

    private void validateNonNegative(
        String field,
        double value,
        List<ValidationError> errors
    ) {
        if (value < 0) {
            errors.add(new ValidationError(
                field,
                "Value must be non-negative"
            ));
        }
    }

    private void validatePositive(
        String field,
        double value,
        List<ValidationError> errors
    ) {
        if (value <= 0) {
            errors.add(new ValidationError(
                field,
                "Value must be positive"
            ));
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
