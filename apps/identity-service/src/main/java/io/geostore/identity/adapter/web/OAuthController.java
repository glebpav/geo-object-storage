package io.geostore.identity.adapter.web;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import io.geostore.identity.application.usecase.ExchangeTokenUseCase;
import io.geostore.identity.application.usecase.IssueAuthorizationCodeUseCase;
import io.geostore.identity.config.IdentitySettings;
import io.geostore.identity.domain.OAuthFailure;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class OAuthController {
    private final IssueAuthorizationCodeUseCase issueAuthorizationCodeUseCase;
    private final ExchangeTokenUseCase exchangeTokenUseCase;
    private final RSAKey rsaKey;
    private final IdentitySettings identitySettings;

    public OAuthController(
        IssueAuthorizationCodeUseCase issueAuthorizationCodeUseCase,
        ExchangeTokenUseCase exchangeTokenUseCase,
        RSAKey rsaKey,
        IdentitySettings identitySettings
    ) {
        this.issueAuthorizationCodeUseCase = issueAuthorizationCodeUseCase;
        this.exchangeTokenUseCase = exchangeTokenUseCase;
        this.rsaKey = rsaKey;
        this.identitySettings = identitySettings;
    }

    @GetMapping("/.well-known/oauth-authorization-server")
    public Map<String, Object> metadata() {
        String base = identitySettings.issuer().toString();
        return Map.of(
            "issuer",
            base,
            "authorization_endpoint",
            base + "/oauth2/authorize",
            "token_endpoint",
            base + "/oauth2/token",
            "jwks_uri",
            base + "/oauth2/jwks",
            "response_types_supported",
            List.of("code"),
            "grant_types_supported",
            List.of(
                "authorization_code",
                "refresh_token",
                "client_credentials"
            ),
            "code_challenge_methods_supported",
            List.of("S256"),
            "token_endpoint_auth_methods_supported",
            List.of(
                "none",
                "client_secret_basic"
            )
        );
    }

    @GetMapping("/oauth2/jwks")
    public Map<String, Object> jwks() {
        return new JWKSet(rsaKey.toPublicJWK()).toJSONObject();
    }

    @GetMapping("/oauth2/authorize")
    public ResponseEntity<Void> authorize(
        @RequestParam MultiValueMap<String, String> query,
        Principal principal
    ) {
        if (!"code".equals(required(
            query,
            "response_type"
        ))
                || !"S256".equals(required(
                    query,
                    "code_challenge_method"
                )))
            throw OAuthFailure.invalidRequest();
        String state = required(
            query,
            "state"
        );
        String redirect = required(
            query,
            "redirect_uri"
        );
        String code =
                issueAuthorizationCodeUseCase.execute(
                        new IssueAuthorizationCodeUseCase.Command(
                            principal.getName(),
                            uuid(required(
                                query,
                                "client_id"
                            )),
                            redirect,
                            required(
                                query,
                                "code_challenge"
                            ),
                            query.getFirst("audience") == null
                                        ? "geo-storage"
                                        : required(
                                            query,
                                            "audience"
                                        )
                        ));
        URI location =
                UriComponentsBuilder.fromUriString(redirect)
                        .queryParam(
                            "code",
                            "{code}"
                        )
                        .queryParam(
                            "state",
                            "{state}"
                        )
                        .encode()
                        .buildAndExpand(
                            code,
                            state
                        )
                        .toUri();
        return ResponseEntity.status(302)
                .cacheControl(CacheControl.noStore())
                .location(location)
                .build();
    }

    @PostMapping(path = "/oauth2/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> exchange(
        @RequestBody MultiValueMap<String, String> form,
        @RequestHeader(name = "Authorization", required = false) String authorization
    ) {
        String grant = required(
            form,
            "grant_type"
        );
        if (authorization != null && !"client_credentials".equals(grant))
            throw OAuthFailure.invalidRequest();
        var request =
                switch (grant) {
                    case "authorization_code" ->
                            new ExchangeTokenUseCase.AuthorizationCode(
                                uuid(required(
                                    form,
                                    "client_id"
                                )),
                                required(
                                    form,
                                    "code"
                                ),
                                required(
                                    form,
                                    "redirect_uri"
                                ),
                                required(
                                    form,
                                    "code_verifier"
                                )
                            );
                    case "refresh_token" ->
                            new ExchangeTokenUseCase.Refresh(
                                uuid(required(
                                    form,
                                    "client_id"
                                )),
                                required(
                                    form,
                                    "refresh_token"
                                )
                            );
                    case "client_credentials" -> basic(
                        authorization,
                        form
                    );
                    default -> throw new OAuthFailure("unsupported_grant_type");
                };
        var result = exchangeTokenUseCase.execute(request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(
            "access_token",
            result.access().value()
        );
        body.put(
            "token_type",
            "Bearer"
        );
        body.put(
            "expires_in",
            result.access().expiresIn()
        );
        if (result.refreshToken() != null) body.put(
            "refresh_token",
            result.refreshToken()
        );
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(
                    "Pragma",
                    "no-cache"
                )
                .body(body);
    }

    private ExchangeTokenUseCase.ClientCredentials basic(
        String header,
        MultiValueMap<String, String> form
    ) {
        if (header == null
                || !header.regionMatches(
                    true,
                    0,
                    "Basic ",
                    0,
                    6
                )
                || form.containsKey("client_secret")
                || form.containsKey("client_id")) throw new OAuthFailure("invalid_client");
        try {
            String credentials =
                    new String(
                        Base64.getDecoder().decode(header.substring(6)),
                        StandardCharsets.UTF_8
                    );
            int colon = credentials.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException();
            String id = URLDecoder.decode(
                credentials.substring(
                    0,
                    colon
                ),
                StandardCharsets.UTF_8
            );
            String secret =
                    URLDecoder.decode(
                        credentials.substring(colon + 1),
                        StandardCharsets.UTF_8
                    );
            return new ExchangeTokenUseCase.ClientCredentials(
                UUID.fromString(id),
                secret,
                required(
                    form,
                    "audience"
                )
            );
        } catch (IllegalArgumentException e) {
            throw new OAuthFailure("invalid_client");
        }
    }

    private String required(
        MultiValueMap<String, String> params,
        String key
    ) {
        var values = params.get(key);
        if (values == null
                || values.size() != 1
                || values.getFirst().isBlank()
                || values.getFirst().length() > 2048) {
            throw OAuthFailure.invalidRequest();
        }
        return values.getFirst();
    }

    private UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw OAuthFailure.invalidRequest();
        }
    }

    @ExceptionHandler(OAuthFailure.class)
    public ResponseEntity<Map<String, String>> error(OAuthFailure failure) {
        if (failure.code().equals("invalid_client")) {
            return ResponseEntity.status(401)
                    .cacheControl(CacheControl.noStore())
                    .header(
                        HttpHeaders.WWW_AUTHENTICATE,
                        "Basic realm=\"Identity\""
                    )
                    .body(Map.of(
                        "error",
                        failure.code()
                    ));
        }
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                    "error",
                    failure.code()
                ));
    }

    @ExceptionHandler(ExchangeTokenUseCase.ReusedRefreshToken.class)
    public ResponseEntity<Map<String, String>> replay() {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                    "error",
                    "invalid_grant"
                ));
    }
}
