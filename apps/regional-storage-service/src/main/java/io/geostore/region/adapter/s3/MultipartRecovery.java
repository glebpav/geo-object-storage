package io.geostore.region.adapter.s3;

import io.geostore.region.application.boundary.MultipartSessions;
import io.geostore.region.application.usecase.multipart.*;
import io.geostore.region.domain.model.MultipartSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

@Component
public class MultipartRecovery {
    private static final Logger log = LoggerFactory.getLogger(MultipartRecovery.class);
    private final MultipartSessions multipartSessions;
    private final AbortMultipartUseCase abortMultipartUseCase;
    private final CompleteMultipartUseCase completeMultipartUseCase;
    private final long expiry;

    public MultipartRecovery(
        MultipartSessions multipartSessions,
        AbortMultipartUseCase abortMultipartUseCase,
        CompleteMultipartUseCase completeMultipartUseCase,
        @Value("${storage.multipart-idle-seconds:86400}") long expiry
    ) {
        this.multipartSessions = multipartSessions;
        this.abortMultipartUseCase = abortMultipartUseCase;
        this.completeMultipartUseCase = completeMultipartUseCase;
        this.expiry = expiry;
    }

    @Scheduled(fixedDelayString = "${storage.multipart-recovery-ms:30000}")
    public void resume() {
        process(
            "ASSEMBLING",
            30,
            completeMultipartUseCase::execute
        );
        process(
            "VERIFIED",
            30,
            completeMultipartUseCase::execute
        );
        process(
            "INVALID",
            30,
            abortMultipartUseCase::execute
        );
        process(
            "ACTIVE",
            expiry,
            key ->
                        multipartSessions.locked(
                            key,
                            true,
                            session -> {
                                    if (multipartSessions.stillIdle(
                                        key.sessionId(),
                                        expiry
                                    )) {
                                        abortMultipartUseCase.execute(key);
                                    }
                                    return null;
                                }
                        )
        );
    }

    private void process(
        String state,
        long quietSeconds,
        Consumer<MultipartSession.Key> work
    ) {
        for (var key : multipartSessions.due(
            state,
            quietSeconds
        )) {
            try {
                work.accept(key);
            } catch (RuntimeException error) {
                log.warn(
                    "Multipart recovery of {} in {} deferred ({})",
                    key.sessionId(),
                    state,
                    error.getClass().getSimpleName()
                );
            }
        }
    }
}
