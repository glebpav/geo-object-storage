package io.geostore.identity.config;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
public class IdentitySecurity {
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService userDetailsService(JdbcClient jdbcClient) {
        return name ->
                jdbcClient
                        .sql(
                                """
                                SELECT u.login, u.password_hash FROM user_login u
                                JOIN identity_principal p ON p.id=u.principal_id WHERE u.login=? AND p.enabled
                                """)
                        .param(name)
                        .query(
                                (rs, row) ->
                                        User.withUsername(rs.getString("login"))
                                                .password(rs.getString("password_hash"))
                                                .roles("USER")
                                                .build())
                        .optional()
                        .orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    @Bean
    JwtDecoder jwtDecoder(
        JWKSet jwkSet,
        IdentitySettings identitySettings,
        Clock clock
    ) {
        var decoder =
                NimbusJwtDecoder.withJwkSource(new ImmutableJWKSet<>(jwkSet))
                        .jwsAlgorithm(SignatureAlgorithm.RS256)
                        .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                            new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType("at+jwt"))
                        ))
                        .build();
        decoder.setJwtValidator(
                JwtValidators.createAtJwtValidator()
                        .issuer(identitySettings.issuer().toString())
                        .audience("geo-identity")
                        .validators(
                                validators -> {
                                    validators.put(
                                        "client_id",
                                        new JwtClaimValidator<String>(
                                            "client_id",
                                            value -> {
                                                        try {
                                                            return value != null
                                                                    && UUID.fromString(value)
                                                                            .toString()
                                                                            .equals(value);
                                                        } catch (IllegalArgumentException ignored) {
                                                            return false;
                                                        }
                                                    }
                                        )
                                    );
                                    validators.put(
                                        "exp",
                                        new JwtClaimValidator<Instant>(
                                            "exp",
                                            expiry ->
                                                            expiry != null
                                                                    && clock.instant()
                                                                            .isBefore(expiry)
                                        )
                                    );
                                })
                        .build());
        return decoder;
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(IdentitySettings identitySettings) {
        var origins = new CorsConfiguration();
        origins.setAllowedOrigins(List.of(identitySettings.consoleOrigin().toString()));
        origins.setAllowedHeaders(List.of(
            "Authorization",
            "Content-Type"
        ));
        origins.setAllowedMethods(List.of(
            "GET",
            "POST",
            "DELETE",
            "OPTIONS"
        ));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(
            "/oauth2/token",
            origins
        );
        source.registerCorsConfiguration(
            "/v1/clients/**",
            origins
        );
        return source;
    }

    @Bean
    @Order(1)
    SecurityFilterChain apiSecurity(HttpSecurity http) throws Exception {
        return http.securityMatcher(
            "/v1/**",
            "/oauth2/token",
            "/oauth2/jwks",
            "/.well-known/**",
            "/actuator/health/**"
        )
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers("/v1/**")
                                        .authenticated()
                                        .anyRequest()
                                        .permitAll())
                .oauth2ResourceServer(resource -> resource.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    SecurityFilterChain browserSecurity(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers("/oauth2/authorize")
                                        .authenticated()
                                        .requestMatchers(
                                            "/login",
                                            "/logout",
                                            "/error"
                                        )
                                        .permitAll()
                                        .anyRequest()
                                        .denyAll())
                .formLogin(Customizer.withDefaults())
                .build();
    }
}
