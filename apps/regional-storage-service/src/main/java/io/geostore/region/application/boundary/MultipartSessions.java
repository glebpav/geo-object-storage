package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.MultipartSession;
import io.geostore.region.domain.model.Upload;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

public interface MultipartSessions {
    UUID create(
        Upload upload,
        MultipartSession.Manifest manifest
    );

    <T> T locked(
        MultipartSession.Key key,
        boolean exclusive,
        Function<MultipartSession, T> work
    );

    List<MultipartSession.Part> parts(UUID id);

    void attach(
        UUID id,
        String storeUploadId
    );

    void state(
        UUID id,
        String state
    );

    void reservePart(
        UUID id,
        int number,
        String checksum
    );

    void acceptPart(
        UUID id,
        int number,
        String receipt
    );

    boolean stillIdle(
        UUID id,
        long quietSeconds
    );

    List<MultipartSession.Key> due(
        String state,
        long quietSeconds
    );
}
