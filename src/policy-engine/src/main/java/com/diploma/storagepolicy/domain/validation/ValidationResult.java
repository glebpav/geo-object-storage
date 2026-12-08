package com.diploma.storagepolicy.domain.validation;

import java.util.List;

public record ValidationResult(
        List<ValidationError> errors
) {

    public ValidationResult {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public boolean valid() {
        return errors.isEmpty();
    }
}
