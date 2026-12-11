package io.geostore.region.application.usecase.multipart;

import io.geostore.region.application.boundary.*;
import io.geostore.region.application.usecase.upload.PublishVerifiedUploadUseCase;
import io.geostore.region.domain.model.*;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.*;
import java.security.*;
import java.util.HexFormat;

@Service
public class CompleteMultipartUseCase {
    private final MultipartSessions multipartSessions;
    private final MultipartStore multipartStore;
    private final UploadJournal uploadJournal;
    private final PublishVerifiedUploadUseCase publishVerifiedUploadUseCase;

    public CompleteMultipartUseCase(
        MultipartSessions multipartSessions,
        MultipartStore multipartStore,
        UploadJournal uploadJournal,
        PublishVerifiedUploadUseCase publishVerifiedUploadUseCase
    ) {
        this.multipartSessions = multipartSessions;
        this.multipartStore = multipartStore;
        this.uploadJournal = uploadJournal;
        this.publishVerifiedUploadUseCase = publishVerifiedUploadUseCase;
    }

    public WriteResult execute(MultipartSession.Key key) {
        multipartSessions.locked(
            key,
            true,
            session -> {
                    if ("ACTIVE".equals(session.state())) {
                        if (multipartSessions.parts(session.id()).size()
                                != session.manifest().count()) {
                            throw new ResponseStatusException(
                                HttpStatus.CONFLICT,
                                "Missing multipart parts"
                            );
                        }
                        multipartSessions.state(
                            session.id(),
                            "ASSEMBLING"
                        );
                    }
                    return null;
                }
        );
        var verified = multipartSessions.locked(
            key,
            true,
            this::assemble
        );
        if (verified == null) {
            throw new ResponseStatusException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "Assembled checksum mismatch"
            );
        }
        var result = publishVerifiedUploadUseCase.execute(verified);
        multipartSessions.locked(
            key,
            true,
            session -> {
                    multipartSessions.state(
                        session.id(),
                        "CLOSED"
                    );
                    return null;
                }
        );
        return result;
    }

    private VerifiedUpload assemble(MultipartSession session) {
        if ("VERIFIED".equals(session.state()) || "CLOSED".equals(session.state())) {
            return session.verified();
        }
        if (!"ASSEMBLING".equals(session.state())) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Upload cannot be completed"
            );
        }
        if (!multipartStore.assembled(session.physicalKey())) {
            multipartStore.complete(
                session,
                multipartSessions.parts(session.id())
            );
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var source = multipartStore.read(session.physicalKey());
                    var input = new DigestInputStream(
                        source,
                        digest
                    )) {
                long length = input.transferTo(OutputStream.nullOutputStream());
                String checksum = HexFormat.of().formatHex(digest.digest());
                if (length != session.manifest().sourceBytes()
                        || !checksum.equals(session.manifest().sourceChecksum())) {
                    multipartSessions.state(
                        session.id(),
                        "INVALID"
                    );
                    uploadJournal.finish(
                        session.id(),
                        false
                    );
                    return null;
                }
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        uploadJournal.verify(session.verified());
        multipartSessions.state(
            session.id(),
            "VERIFIED"
        );
        return session.verified();
    }
}
