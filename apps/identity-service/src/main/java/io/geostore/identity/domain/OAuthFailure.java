package io.geostore.identity.domain;

public final class OAuthFailure extends RuntimeException {
    private final String code;

    public OAuthFailure(String code) {
        super(code);
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static OAuthFailure invalidRequest() {
        return new OAuthFailure("invalid_request");
    }

    public static OAuthFailure invalidGrant() {
        return new OAuthFailure("invalid_grant");
    }
}
