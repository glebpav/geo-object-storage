package io.geostore.region.application.usecase.upload;

import io.geostore.region.application.boundary.AccessRules;
import io.geostore.region.application.boundary.ObjectStore;
import io.geostore.region.application.boundary.UploadJournal;
import io.geostore.region.domain.model.Upload;
import io.geostore.region.domain.model.VerifiedUpload;
import io.geostore.region.domain.model.WriteResult;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class PutObjectUseCase {
    private final AccessRules accessRules;
    private final UploadJournal uploadJournal;
    private final ObjectStore objectStore;
    private final PublishVerifiedUploadUseCase publishVerifiedUploadUseCase;

    public PutObjectUseCase(
        AccessRules accessRules,
        UploadJournal uploadJournal,
        ObjectStore objectStore,
        PublishVerifiedUploadUseCase publishVerifiedUploadUseCase
    ) {
        this.accessRules = accessRules;
        this.uploadJournal = uploadJournal;
        this.objectStore = objectStore;
        this.publishVerifiedUploadUseCase = publishVerifiedUploadUseCase;
    }

    public WriteResult execute(
        Upload upload,
        InputStream body,
        long declaredLength
    )
            throws IOException {
        accessRules.require(
            upload.bucketId(),
            upload.ownerId(),
            AccessRules.Action.WRITE
        );
        UUID id = UUID.randomUUID();
        String physicalKey = "representations/" + id;
        uploadJournal.begin(
            id,
            physicalKey,
            upload
        );
        var temporary = Files.createTempFile(
            "geo-incoming-",
            ".part"
        );
        VerifiedUpload verifiedUpload;
        try {
            MessageDigest digest = sha256();
            long size;
            try (var input = new DigestInputStream(
                body,
                digest
            );
                    var file = Files.newOutputStream(temporary)) {
                size = input.transferTo(file);
            }
            if (declaredLength >= 0 && size != declaredLength) {
                throw new IOException("Received body length differs from Content-Length");
            }
            String checksum = HexFormat.of().formatHex(digest.digest());
            objectStore.putVerified(
                physicalKey,
                temporary,
                size,
                checksum
            );
            verifiedUpload = new VerifiedUpload(
                upload,
                id,
                physicalKey,
                size,
                checksum
            );
        } catch (IOException | RuntimeException failure) {
            objectStore.remove(physicalKey);
            uploadJournal.finish(
                id,
                false
            );
            throw failure;
        } finally {
            Files.deleteIfExists(temporary);
        }
        uploadJournal.verify(verifiedUpload);
        return publishVerifiedUploadUseCase.execute(verifiedUpload);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
