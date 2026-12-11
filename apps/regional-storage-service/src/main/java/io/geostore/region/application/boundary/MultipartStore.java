package io.geostore.region.application.boundary;

import io.geostore.region.domain.model.MultipartSession;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

public interface MultipartStore {
    String open(String key);

    String put(
            MultipartSession session,
            int number,
            Path payload,
            String checksum
    );

    boolean assembled(String key);

    void complete(
            MultipartSession session,
            List<MultipartSession.Part> parts
    );

    InputStream read(String key);

    void abort(MultipartSession session);
}
