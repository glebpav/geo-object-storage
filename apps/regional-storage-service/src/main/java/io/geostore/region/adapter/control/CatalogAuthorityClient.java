package io.geostore.region.adapter.control;

import io.geostore.region.application.boundary.ReadAuthority;
import io.geostore.region.domain.model.CatalogRecord;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

@Component
public class CatalogAuthorityClient implements ReadAuthority {
    private final ControlClient controlClient;
    private final String regionId;

    public CatalogAuthorityClient(
        ControlClient controlClient,
        @Value("${REGION_ID}") String regionId
    ) {
        this.controlClient = controlClient;
        this.regionId = regionId;
    }

    @Override
    public CatalogRecord resolve(
        UUID bucketId,
        String key
    ) {
        try {
            var route =
                    controlClient
                            .api()
                            .get()
                            .uri(
                                    builder ->
                                            builder.path("/internal/v1/route")
                                                    .queryParam(
                                                        "bucketId",
                                                        "{bucket}"
                                                    )
                                                    .queryParam(
                                                        "key",
                                                        "{key}"
                                                    )
                                                    .build(
                                                        bucketId,
                                                        key
                                                    ))
                            .retrieve()
                            .body(CatalogRecord.class);
            if (route == null || !bucketId.equals(route.bucketId()) || !key.equals(route.key())) {
                throw new IllegalStateException("Invalid catalog response");
            }
            return route;
        } catch (HttpClientErrorException.NotFound missing) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Object does not exist",
                missing
            );
        } catch (RestClientException error) {
            throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Catalog unavailable",
                error
            );
        }
    }

    @Override
    public void acknowledge(
        UUID barrierId,
        long revision
    ) {
        controlClient
                .api()
                .post()
                .uri(
                    "/internal/v1/operations/{id}/acks",
                    barrierId
                )
                .body(Map.of(
                    "regionId",
                    regionId,
                    "revision",
                    revision
                ))
                .retrieve()
                .toBodilessEntity();
    }
}
