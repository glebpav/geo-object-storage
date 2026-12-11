package io.geostore.control.adapter.web.links;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.geostore.control.application.usecase.links.IssueLinkUseCase;
import io.geostore.control.application.usecase.links.ResolveBrowserRouteUseCase;
import io.geostore.control.domain.model.links.DownloadLinkRejected;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.util.UUID;

class DownloadLinkErrorsTest {
    private final ResolveBrowserRouteUseCase resolveBrowserRouteUseCase = mock();
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new StorageLinksController(
        new IssueLinkUseCase(
            mock(),
            mock(),
            URI.create("https://storage.invalid"),
            60
        ),
        resolveBrowserRouteUseCase,
        mock(),
        "",
        "A"
    )).setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void lifetimeOutsideConfiguredBoundsIsBadRequest() throws Exception {
        var jwt = Jwt.withTokenValue("test").header(
            "alg",
            "RS256"
        ).subject(UUID.randomUUID().toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        mockMvc.perform(post(
            "/v1/buckets/{bucketId}/links",
            UUID.randomUUID()
        ).param(
            "key",
            "file"
        ).contentType(MediaType.APPLICATION_JSON).content("{\"ttlSeconds\":61}"))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @CsvSource({"ACCESS_WITHDRAWN,403", "OBJECT_MISSING,404", "REVISION_REPLACED,410", "NO_SERVING_REGION,503"})
    void openingLinkPreservesStatusAndPreventsCaching(
        DownloadLinkRejected.Reason reason,
        int expectedStatus
    ) throws Exception {
        when(resolveBrowserRouteUseCase.execute(any())).thenThrow(new DownloadLinkRejected(
            reason,
            reason.name()
        ));
        mockMvc.perform(get("/s/test"))
                .andExpect(status().is(expectedStatus))
                .andExpect(header().string(
                    "Cache-Control",
                    "no-store"
                ));
    }
}
