package io.geostore.sdk.auth;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** The application opens authorizationUri in its browser and passes the callback to complete. */
public final class PkceLogin {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final String verifier = randomValue();
    private final String state = randomValue();
    private final URI redirectUri;
    private final URI authorizationUri;
    private final OAuthSession oauthSession;
    private boolean completed;

    PkceLogin(
        URI issuer,
        String clientId,
        URI redirectUri,
        OAuthSession oauthSession
    ) {
        boolean loopback =
                ("127.0.0.1".equals(redirectUri.getHost()) || "[::1]".equals(redirectUri.getHost()))
                        && "http".equals(redirectUri.getScheme());
        if ((!loopback && !"https".equals(redirectUri.getScheme()))
                || redirectUri.getHost() == null
                || redirectUri.getRawQuery() != null
                || redirectUri.getRawFragment() != null
                || redirectUri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Invalid registered redirect URI");
        }
        this.oauthSession = oauthSession;
        this.redirectUri = redirectUri;
        String query =
                OAuthSession.form(
                        Map.of(
                            "response_type",
                            "code",
                            "client_id",
                            clientId,
                            "redirect_uri",
                            redirectUri.toString(),
                            "audience",
                            "geo-storage",
                            "code_challenge_method",
                            "S256",
                            "code_challenge",
                            challenge(),
                            "state",
                            state
                        ));
        authorizationUri = URI.create(issuer.resolve("/oauth2/authorize") + "?" + query);
    }

    public URI authorizationUri() {
        return authorizationUri;
    }

    public synchronized void complete(URI callback) throws IOException, InterruptedException {
        if (completed
                || !redirectUri.toString().equals(callback.toString().split(
                    "\\?",
                    2
                )[0])
                || callback.getRawQuery() == null
                || callback.getRawFragment() != null) {
            throw new IOException("Unexpected login callback");
        }
        var params = new HashMap<String, String>();
        for (String field : callback.getRawQuery().split("&")) {
            String[] pair = field.split(
                "=",
                2
            );
            if (pair.length != 2
                    || params.putIfAbsent(
                        URLDecoder.decode(
                            pair[0],
                            StandardCharsets.UTF_8
                        ),
                        URLDecoder.decode(
                            pair[1],
                            StandardCharsets.UTF_8
                        )
                    )
                            != null) {
                throw new IOException("Malformed login callback");
            }
        }
        if (!state.equals(params.get("state")) || !params.containsKey("code")) {
            throw new IOException("Login did not return an authorized code");
        }
        completed = true;
        oauthSession.exchange(
                Map.of(
                    "grant_type",
                    "authorization_code",
                    "code",
                    params.get("code"),
                    "redirect_uri",
                    redirectUri.toString(),
                    "code_verifier",
                    verifier
                ));
    }

    boolean matchesState(URI callback) {
        String query = callback.getRawQuery();
        if (query == null) {
            return false;
        }
        return java.util.Arrays.asList(query.split("&")).contains("state=" + state);
    }

    private String challenge() {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
