package com.diploma.storagepolicy.domain.validation;

public record ValidationError(
        String field,
        String message
) {
}
