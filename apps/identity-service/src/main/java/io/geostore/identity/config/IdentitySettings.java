package io.geostore.identity.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.nio.file.Path;
import java.util.UUID;

@Component
public record IdentitySettings(
        @Value("${IDENTITY_ISSUER:https://localhost:18447}") URI issuer,
        @Value("${IDENTITY_CONSOLE_ORIGIN:https://localhost:18448}") URI consoleOrigin,
        @Value("${IDENTITY_SDK_REDIRECT:http://127.0.0.1:17173/callback}") URI sdkRedirect,
        @Value("${IDENTITY_SIGNING_KEY_FILE}") Path signingFile,
        @Value("${IDENTITY_ADMIN_LOGIN:admin}") String adminLogin,
        @Value("${IDENTITY_ADMIN_ID:00000000-0000-4000-8000-000000000001}") UUID adminId,
        @Value("${IDENTITY_ADMIN_PASSWORD_FILE}") Path passwordFile,
        @Value("${IDENTITY_CLIENTS_FILE}") Path seedClientsFile
) {
    public static final UUID CONSOLE = UUID.fromString("00000000-0000-4000-8000-000000000090");
    public static final UUID SDK = UUID.fromString("00000000-0000-4000-8000-000000000091");
}
