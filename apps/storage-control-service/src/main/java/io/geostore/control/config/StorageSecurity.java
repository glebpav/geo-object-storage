package io.geostore.control.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;
import java.util.UUID;

@Configuration
class StorageSecurity {
    private JwtDecoder jwtDecoder(
        String issuer,
        String jwks,
        String audience
    ) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).validateType(false).build();
        var standard =
                new DelegatingOAuth2TokenValidator<>(
                    new JwtTimestampValidator(),
                    new JwtIssuerValidator(issuer)
                );
        decoder.setJwtValidator(
                jwt -> {
                    var validation = standard.validate(jwt);
                    if (validation.hasErrors()) {
                        return validation;
                    }
                    try {
                        UUID.fromString(jwt.getSubject());
                    } catch (IllegalArgumentException | NullPointerException invalid) {
                        return invalidToken();
                    }
                    if (!"at+jwt".equals(jwt.getHeaders().get("typ"))
                            || jwt.getExpiresAt() == null
                            || !java.time.Instant.now().isBefore(jwt.getExpiresAt())
                            || !jwt.getAudience().contains(audience)) {
                        return invalidToken();
                    }
                    return OAuth2TokenValidatorResult.success();
                });
        return decoder;
    }

    @Bean
    SecurityFilterChain storageApi(
        HttpSecurity httpSecurity,
        @Value("${IDENTITY_ISSUER}") String issuer,
        @Value("${IDENTITY_JWKS_URI}") String jwks,
        @Value("${CONSOLE_ORIGIN:https://localhost:18448}") String consoleOrigin
    )
            throws Exception {
        var corsPolicy = new CorsConfiguration();
        corsPolicy.setAllowedOrigins(List.of(consoleOrigin));
        corsPolicy.setAllowedMethods(List.of(
            "GET",
            "POST",
            "PUT",
            "DELETE",
            "OPTIONS"
        ));
        corsPolicy.setAllowedHeaders(
                List.of(
                    "Authorization",
                    "Content-Type",
                    "X-Operation-Id",
                    "X-Expected-Revision"
                ));
        var cors = new UrlBasedCorsConfigurationSource();
        cors.registerCorsConfiguration(
            "/v1/**",
            corsPolicy
        );
        var client = manager(
            issuer,
            jwks,
            "geo-storage"
        );
        var internal = manager(
            issuer,
            jwks,
            "geo-internal"
        );
        httpSecurity
                .csrf(csrf -> csrf.disable())
                .cors(config -> config.configurationSource(cors))
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        requests ->
                                requests.dispatcherTypeMatchers(
                                                jakarta.servlet.DispatcherType.ERROR)
                                        .permitAll()
                                        .requestMatchers(
                                            "/actuator/health",
                                            "/actuator/health/**"
                                        )
                                        .permitAll()
                                        .requestMatchers(
                                            org.springframework.http.HttpMethod.GET,
                                            "/s/*",
                                            "/public/v1/objects",
                                            "/public/v1/link-keys"
                                        )
                                        .permitAll()
                                        .requestMatchers("/internal/**")
                                        .authenticated()
                                        .requestMatchers("/v1/**")
                                        .authenticated()
                                        .anyRequest()
                                        .denyAll())
                .oauth2ResourceServer(
                        resource ->
                                resource.authenticationManagerResolver(
                                        request ->
                                                request.getServletPath().startsWith("/internal/")
                                                        ? internal
                                                        : client));
        return httpSecurity.build();
    }

    private AuthenticationManager manager(
        String issuer,
        String jwks,
        String audience
    ) {
        var provider = new JwtAuthenticationProvider(jwtDecoder(
            issuer,
            jwks,
            audience
        ));
        return provider::authenticate;
    }

    private static OAuth2TokenValidatorResult invalidToken() {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }
}
