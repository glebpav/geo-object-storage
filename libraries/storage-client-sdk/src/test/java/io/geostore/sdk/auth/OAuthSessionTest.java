package io.geostore.sdk.auth;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OAuthSessionTest {
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final URI issuer = URI.create("https://identity.example");
    private final URI callback = URI.create("http://127.0.0.1:17173/callback");

    @Test
    void refusesToForwardClientCredentialsToAnInsecureOrRedirectingServer() {
        assertThrows(IllegalArgumentException.class, () -> OAuthSession.service(
                httpClient, URI.create("http://identity.example"), "client", "secret"
        ));
        var follows = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
        assertThrows(IllegalArgumentException.class, () -> OAuthSession.service(
                follows, issuer, "client", "secret"
        ));
    }

    @Test
    void bindsEachLoginToAnIndependentChallengeAndCallbackBeforeAnyExchange() {
        var session = OAuthSession.user(httpClient, issuer, "public-client", RefreshTokenStore.inMemory());
        var first = session.beginLogin(callback);
        var second = session.beginLogin(callback);
        assertNotEquals(first.authorizationUri(), second.authorizationUri());
        assertTrue(first.authorizationUri().getRawQuery().contains("code_challenge_method=S256"));
        assertFalse(first.authorizationUri().getRawQuery().contains("code_verifier"));
        assertThrows(IOException.class, () -> first.complete(URI.create(callback + "?state=wrong&code=abc")));
        assertThrows(OAuthSession.LoginRequiredException.class, session::accessToken);
    }
}
