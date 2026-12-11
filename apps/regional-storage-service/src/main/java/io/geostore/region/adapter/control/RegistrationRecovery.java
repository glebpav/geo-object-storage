package io.geostore.region.adapter.control;

import io.geostore.region.adapter.persistence.JdbcUploadJournal;
import io.geostore.region.application.usecase.upload.CleanAbandonedUploadsUseCase;
import io.geostore.region.application.usecase.upload.PublishVerifiedUploadUseCase;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RegistrationRecovery {
    private static final Logger log = LoggerFactory.getLogger(RegistrationRecovery.class);
    private final JdbcUploadJournal jdbcUploadJournal;
    private final PublishVerifiedUploadUseCase publishVerifiedUploadUseCase;

    private final CleanAbandonedUploadsUseCase cleanAbandonedUploadsUseCase;

    public RegistrationRecovery(
        JdbcUploadJournal jdbcUploadJournal,
        PublishVerifiedUploadUseCase publishVerifiedUploadUseCase,
        CleanAbandonedUploadsUseCase cleanAbandonedUploadsUseCase
    ) {
        this.jdbcUploadJournal = jdbcUploadJournal;
        this.publishVerifiedUploadUseCase = publishVerifiedUploadUseCase;
        this.cleanAbandonedUploadsUseCase = cleanAbandonedUploadsUseCase;
    }

    @Scheduled(fixedDelayString = "${registration.recovery-delay-ms:5000}")
    public void resumeVerifiedWrites() {
        for (var upload : jdbcUploadJournal.awaitingRegistration()) {
            try {
                publishVerifiedUploadUseCase.execute(upload);
            } catch (RuntimeException error) {
                jdbcUploadJournal.defer(upload.representationId());
                log.warn(
                    "Registration deferred for attempt {} ({})",
                    upload.representationId(),
                    error.getClass().getSimpleName()
                );
            }
        }
        cleanAbandonedUploadsUseCase.execute();
    }
}
