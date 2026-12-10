package io.geostore.sdk.auth;

import java.io.IOException;

public interface AccessTokenProvider {
    String accessToken() throws IOException, InterruptedException;

    void invalidate(String rejectedToken);
}
