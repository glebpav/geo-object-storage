package io.geostore.region.adapter.web;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.geostore.region.application.usecase.multipart.AbortMultipartUseCase;
import io.geostore.region.application.usecase.multipart.CompleteMultipartUseCase;
import io.geostore.region.application.usecase.multipart.MultipartStatusUseCase;
import io.geostore.region.application.usecase.multipart.UploadPartUseCase;
import io.geostore.region.application.usecase.probe.MeasureUploadUseCase;
import io.geostore.region.domain.model.UploadRejected;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

class UploadErrorsTest {
    private final UploadPartUseCase uploadPartUseCase = mock();
    private final CompleteMultipartUseCase completeMultipartUseCase = mock();
    private final AbortMultipartUseCase abortMultipartUseCase = mock();
    private final MultipartStatusUseCase multipartStatusUseCase = mock();
    private final MeasureUploadUseCase measureUploadUseCase = mock();
    private final String bucketPath = "/v1/buckets/" + UUID.randomUUID();
    private final String sessionPath = bucketPath + "/uploads/" + UUID.randomUUID();
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
            new MultipartController(
                mock(),
                mock(),
                uploadPartUseCase,
                completeMultipartUseCase,
                abortMultipartUseCase,
                multipartStatusUseCase
            ),
            new ProbeController(measureUploadUseCase)
        ).setControllerAdvice(new UploadErrors())
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
            .build();

    UploadErrorsTest() {
        var jwt = Jwt.withTokenValue("test").header(
            "alg",
            "RS256"
        ).subject(UUID.randomUUID().toString()).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void multipartReportsInvalidPartConflictMissingSessionAndWholeChecksumMismatch() throws Exception {
        doThrow(rejected(UploadRejected.Reason.INVALID_PART)).when(uploadPartUseCase).execute(
            any(),
            anyInt(),
            anyString(),
            anyLong(),
            any()
        );
        mockMvc.perform(put(sessionPath + "/parts/1").header(
            "X-Part-SHA256",
            "digest"
        ).content("data")).andExpect(status().isBadRequest());
        doThrow(rejected(UploadRejected.Reason.SESSION_CONFLICT)).when(abortMultipartUseCase).execute(any());
        mockMvc.perform(delete(sessionPath)).andExpect(status().isConflict());
        when(multipartStatusUseCase.execute(any())).thenThrow(rejected(UploadRejected.Reason.UNKNOWN_SESSION));
        mockMvc.perform(get(sessionPath)).andExpect(status().isNotFound());
        when(completeMultipartUseCase.execute(any()))
                .thenThrow(rejected(UploadRejected.Reason.ASSEMBLED_CHECKSUM_MISMATCH));
        mockMvc.perform(post(sessionPath + "/complete")).andExpect(status().is(422));
    }

    @Test
    void probeReportsOversizeAndInconsistentLengthSeparately() throws Exception {
        doThrow(rejected(UploadRejected.Reason.PROBE_TOO_LARGE))
                .doThrow(rejected(UploadRejected.Reason.PROBE_LENGTH_MISMATCH))
                .when(measureUploadUseCase).execute(
                    any(),
                    any(),
                    anyLong(),
                    any()
                );
        mockMvc.perform(post(bucketPath + "/probes")).andExpect(status().is(413));
        mockMvc.perform(post(bucketPath + "/probes")).andExpect(status().isBadRequest());
    }

    private UploadRejected rejected(UploadRejected.Reason reason) {
        return new UploadRejected(
            reason,
            reason.name()
        );
    }
}
