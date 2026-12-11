package io.geostore.sdk.transfer;

import io.geostore.sdk.auth.AccessTokenProvider;
import io.geostore.sdk.routing.RegionSelector;

import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Composes regional route resolution and a verified, resumable download for the public SDK facade.
 */
public final class RegionalDownloads {
    private final TransferHttp transferHttp;
    private final RegionSelector regionSelector;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public RegionalDownloads(
        HttpClient httpClient,
        AccessTokenProvider accessTokenProvider,
        RegionSelector regionSelector
    ) {
        this.transferHttp = new TransferHttp(
            httpClient,
            accessTokenProvider
        );
        this.regionSelector = regionSelector;
    }

    /** trustedRegions and orderedRegions are obtained from the control service bootstrap. */
    public void downloadTo(
        Path target,
        UUID bucketId,
        String key,
        Map<String, URI> trustedRegions,
        List<String> orderedRegions,
        int rangeBytes
    )
            throws IOException, InterruptedException {
        var order = orderedRegions.stream().distinct().filter(trustedRegions::containsKey).toList();
        if (order.isEmpty()) {
            throw new IOException("No trusted read region");
        }
        String path =
                "/v1/buckets/"
                        + bucketId
                        + "/object?key="
                        + URLEncoder.encode(
                            key,
                            StandardCharsets.UTF_8
                        );
        UUID readId = UUID.randomUUID();
        String origin = order.getFirst();
        var logicalRead =
                new HashMap<>(
                        Map.of(
                            "X-Logical-Read-Id",
                            readId.toString(),
                            "X-Read-Origin",
                            origin
                        ));
        var downloader =
                new ResumableDownloads(
                    transferHttp,
                    logicalRead,
                    candidate -> {
                            String name =
                                    trustedRegions.entrySet().stream()
                                            .filter(
                                                    e ->
                                                            e.getValue()
                                                                    .getAuthority()
                                                                    .equalsIgnoreCase(
                                                                            candidate
                                                                                    .objectUrl()
                                                                                    .getAuthority()))
                                            .map(Map.Entry::getKey)
                                            .findFirst()
                                            .orElseThrow();
                            return regionSelector.begin(
                                RegionSelector.Direction.DOWNLOAD,
                                name
                            );
                        }
                );
        ResumableDownloads.RouteResolver route =
                failed -> {
                    IOException unavailable = null;
                    boolean newRead =
                            failed == null
                                    && readId.toString()
                                            .equals(logicalRead.get("X-Logical-Read-Id"));
                    for (String entry : order) {
                        try {
                            if (newRead) logicalRead.put(
                                "X-Read-Origin",
                                entry
                            );
                            URI lookup =
                                    trustedRegions
                                            .get(entry)
                                            .resolve(
                                                    path
                                                            + "&routeOnly=true&refresh="
                                                            + (failed != null));
                            return resolve(
                                lookup,
                                bucketId,
                                key,
                                path,
                                logicalRead,
                                trustedRegions,
                                order,
                                failed
                            );
                        } catch (IOException e) {
                            if (e instanceof TransferHttp.StatusException failure
                                    && !failure.transientFailure()) {
                                throw e;
                            }
                            unavailable = e;
                        }
                    }
                    throw new IOException(
                        "No region could resolve this download",
                        unavailable
                    );
                };
        downloader.downloadTo(
            target,
            bucketId + "/" + key,
            route,
            rangeBytes
        );
    }

    private ResumableDownloads.Candidate resolve(
        URI lookup,
        UUID bucketId,
        String key,
        String path,
        Map<String, String> logicalRead,
        Map<String, URI> trusted,
        List<String> order,
        ResumableDownloads.Candidate failed
    )
            throws IOException, InterruptedException {
        var response = transferHttp.send(
            lookup,
            "GET",
            BodyPublishers.noBody(),
            logicalRead
        );
        try (var input = response.body()) {
            if (response.statusCode() != 200) {
                throw new TransferHttp.StatusException(response.statusCode());
            }
            if (!response.headers().firstValue("X-Storage-Response").orElse("").equals("route")) {
                throw new IOException("Expected a regional catalog response");
            }
            byte[] body = input.readNBytes(1024 * 1024 + 1);
            if (body.length > 1024 * 1024) {
                throw new IOException("Oversized download route");
            }
            Route route = objectMapper.readValue(
                body,
                Route.class
            );
            if (!bucketId.equals(route.bucketId)
                    || !key.equals(route.key)
                    || route.replicas == null) {
                throw new IOException("Regional catalog returned a different object");
            }
            Map<String, ResumableDownloads.Candidate> candidates = new HashMap<>();
            Map<String, Long> sizes = new HashMap<>();
            String failedRegion = null;
            for (Replica replica : route.replicas) {
                URI configured = trusted.get(replica.regionId);
                if (configured == null || !configured.equals(replica.endpoint)) {
                    continue;
                }
                URI url = configured.resolve(path);
                var candidate =
                        new ResumableDownloads.Candidate(
                            url,
                            route.revisionId,
                            route.sourceSize,
                            route.checksum,
                            replica.representationId,
                            replica.profile,
                            replica.encodedLength,
                            replica.encodedChecksum
                        );
                if (candidates.put(
                    replica.regionId,
                    candidate
                ) != null) {
                    throw new IOException("Ambiguous regional replica");
                }
                sizes.put(
                    replica.regionId,
                    replica.encodedLength
                );
                if (failed != null && failed.objectUrl().equals(url)) {
                    failedRegion = replica.regionId;
                }
            }
            if (sizes.isEmpty()) {
                throw new IOException("Route contains no trusted available replica");
            }
            if (sizes.size() > 1 && failedRegion != null) {
                sizes.remove(failedRegion);
            }
            String selected = regionSelector.chooseDownload(
                sizes,
                order
            );
            return candidates.get(selected);
        }
    }

    private record Route(
            UUID bucketId,
            String key,
            UUID revisionId,
            long sourceSize,
            String checksum,
            List<Replica> replicas) {}

    private record Replica(
            String regionId,
            URI endpoint,
            UUID representationId,
            String profile,
            long encodedLength,
            String encodedChecksum) {}
}
