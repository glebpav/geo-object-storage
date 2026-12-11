package io.geostore.region.application.usecase.multipart;

import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.MultipartSession;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Service
public class UploadPartUseCase {
    private final AccessRules accessRules;
    private final MultipartSessions multipartSessions;
    private final MultipartStore multipartStore;

    public UploadPartUseCase(
        AccessRules accessRules,
        MultipartSessions multipartSessions,
        MultipartStore multipartStore
    ) {
        this.accessRules = accessRules;
        this.multipartSessions = multipartSessions;
        this.multipartStore = multipartStore;
    }

    public void execute(
        MultipartSession.Key key,
        int number,
        String checksum,
        long length,
        InputStream source
    )
            throws IOException, NoSuchAlgorithmException {
        accessRules.require(
            key.bucketId(),
            key.ownerId(),
            AccessRules.Action.WRITE
        );
        multipartSessions.locked(
            key,
            false,
            session -> {
                    requireActive(session);
                    if (number < 1
                            || number > session.manifest().count()
                            || session.manifest().length(number) != length) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "Invalid part boundaries"
                        );
                    }
                    return null;
                }
        );
        Path temporary = Files.createTempFile(
            "geo-part-",
            ".part"
        );
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(
                source,
                digest
            );
                    var output = Files.newOutputStream(temporary)) {
                byte[] block = new byte[64 * 1024];
                long received = 0;
                int count;
                while ((count = input.read(block)) != -1) {
                    received += count;
                    if (received > length) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "Oversized part"
                        );
                    }
                    output.write(
                        block,
                        0,
                        count
                    );
                }
                if (received != length) {
                    throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Incomplete part"
                    );
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!actual.equalsIgnoreCase(checksum)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Part checksum mismatch"
                );
            }
            multipartSessions.locked(
                key,
                true,
                session -> {
                        accessRules.require(
                            key.bucketId(),
                            key.ownerId(),
                            AccessRules.Action.WRITE
                        );
                        requireActive(session);
                        multipartSessions.reservePart(
                            session.id(),
                            number,
                            actual
                        );
                        return null;
                    }
            );
            multipartSessions.locked(
                key,
                false,
                session -> {
                        requireActive(session);
                        String receipt = multipartStore.put(
                            session,
                            number,
                            temporary,
                            actual
                        );
                        multipartSessions.acceptPart(
                            session.id(),
                            number,
                            receipt
                        );
                        return null;
                    }
            );
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void requireActive(MultipartSession session) {
        if (!"ACTIVE".equals(session.state()) || session.storeUploadId() == null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Upload no longer accepts parts"
            );
        }
    }
}
