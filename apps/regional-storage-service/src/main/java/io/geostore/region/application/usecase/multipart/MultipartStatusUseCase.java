package io.geostore.region.application.usecase.multipart;

import io.geostore.region.application.boundary.MultipartSessions;
import io.geostore.region.domain.model.MultipartSession;

import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class MultipartStatusUseCase {
    public record Part(int number, String checksum) {}

    public record Status(String status, List<Part> parts) {}

    private final MultipartSessions multipartSessions;

    public MultipartStatusUseCase(MultipartSessions multipartSessions) {
        this.multipartSessions = multipartSessions;
    }

    public Status execute(MultipartSession.Key key) {
        return multipartSessions.locked(
            key,
            false,
            session ->
                        new Status(
                            session.state(),
                            multipartSessions.parts(session.id()).stream()
                                        .map(part -> new Part(
                                            part.number(),
                                            part.checksum()
                                        ))
                                        .toList()
                        )
        );
    }
}
