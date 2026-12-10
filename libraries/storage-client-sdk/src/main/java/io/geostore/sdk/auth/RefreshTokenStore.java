package io.geostore.sdk.auth;

import java.io.IOException;
import java.util.Optional;

/** Supply a platform credential store to retain a login across application restarts. */
public interface RefreshTokenStore {
    Optional<String> load() throws IOException;
    void save(String token) throws IOException;
    void clear() throws IOException;

    static RefreshTokenStore inMemory() {
        return new RefreshTokenStore() {
            private String refreshToken;

            public synchronized Optional<String> load() {
                return Optional.ofNullable(refreshToken);
            }

            public synchronized void save(String token) {
                refreshToken = token;
            }

            public synchronized void clear() {
                refreshToken = null;
            }
        };
    }
}
