package io.geostore.region.application.usecase.multipart;

import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.MultipartSession;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AbortMultipartUseCase {
    private final MultipartStore multipartStore;
    private final MultipartSessions multipartSessions;
    private final ObjectStore objectStore;
    private final UploadJournal uploadJournal;

    public AbortMultipartUseCase(
        MultipartStore multipartStore,
        MultipartSessions multipartSessions,
        ObjectStore objectStore,
        UploadJournal uploadJournal
    ) {
        this.multipartStore = multipartStore;
        this.multipartSessions = multipartSessions;
        this.objectStore = objectStore;
        this.uploadJournal = uploadJournal;
    }

    public void execute(MultipartSession.Key key) {
        multipartSessions.locked(
            key,
            true,
            session -> {
                    switch (session.state()) {
                        case "ACTIVE" -> multipartStore.abort(session);
                        case "INVALID" -> objectStore.remove(session.physicalKey());
                        case "ABORTED" -> {
                            return null;
                        }
                        default ->
                                throw new ResponseStatusException(
                                    HttpStatus.CONFLICT,
                                    "Assembly or publication has started"
                                );
                    }
                    multipartSessions.state(
                        session.id(),
                        "ABORTED"
                    );
                    uploadJournal.finish(
                        session.id(),
                        false
                    );
                    return null;
                }
        );
    }
}
