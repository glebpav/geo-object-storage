package io.geostore.control.application.usecase.object;

import io.geostore.control.application.boundary.ObjectRoutes;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ResolveObjectRouteUseCase {
    private final ObjectRoutes objectRoutes;

    public ResolveObjectRouteUseCase(ObjectRoutes objectRoutes) {
        this.objectRoutes = objectRoutes;
    }

    public ObjectRoutes.Route execute(
        UUID bucketId,
        String key
    ) {
        return objectRoutes.read(
            bucketId,
            key,
            null
        );
    }
}
