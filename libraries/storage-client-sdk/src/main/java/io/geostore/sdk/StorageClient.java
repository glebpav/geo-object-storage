package io.geostore.sdk;

import io.geostore.sdk.auth.AccessTokenProvider;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.ObjectMapper;

/** Thread-safe client. A caller supplying its HTTP client retains ownership of that client. */
public final class StorageClient implements AutoCloseable {
    public record WriteReceipt(
            UUID operationId,
            UUID revisionId,
            String status,
            UUID actualRevision,
            UUID expectedRevision,
            UUID representationId
    ) {}

    public record Region(String id, URI endpoint) {
        public Region {
            requireSecureOrigin(endpoint);
        }
    }

    public record Bootstrap(
            List<Region> regions,
            String recommendedRegion,
            String fallbackRegion,
            long freshnessMs,
            long minProbePauseMs,
            int probeBytes
    ) {
        public Bootstrap {
            regions = List.copyOf(regions);
        }

        public URI endpoint(String id) throws IOException {
            return regions.stream().filter(region -> region.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IOException("Region outside bootstrap directory")).endpoint();
        }
    }

    public static final class UnknownWrite extends IOException {
        private final UUID operationId;

        UnknownWrite(UUID operationId, IOException cause) {
            super("Write outcome is unknown for operation " + operationId, cause);
            this.operationId = operationId;
        }

        public UUID operationId() {
            return operationId;
        }
    }

    public static final class HttpFailure extends IOException {
        private final int status;

        HttpFailure(int status) {
            super("Storage request returned HTTP " + status);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final URI center;
    private final String regionHint;
    private final HttpClient httpClient;
    private final AccessTokenProvider accessTokenProvider;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();
    private final Duration timeout;
    private CompletableFuture<Bootstrap> initializing;

    public StorageClient(
            URI center,
            String regionHint,
            HttpClient httpClient,
            AccessTokenProvider accessTokenProvider,
            Duration timeout
    ) {
        requireSecureOrigin(center);
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("A positive timeout and disabled HTTP redirects are required");
        }
        this.center = center;
        this.regionHint = regionHint;
        this.httpClient = httpClient;
        this.accessTokenProvider = Objects.requireNonNull(accessTokenProvider);
        this.timeout = timeout;
        initialize();
    }

    private synchronized CompletableFuture<Bootstrap> initialize() {
        if (initializing == null || initializing.isCompletedExceptionally()) {
            initializing = CompletableFuture.supplyAsync(() -> {
                var uri = center.resolve("/v1/bootstrap" + (regionHint == null ? "" : "?regionHint=" + encode(regionHint)));
                try {
                    var response = send(HttpRequest.newBuilder(uri).GET());
                    require(response, 200);
                    return objectMapper.readValue(response.body(), Bootstrap.class);
                } catch (IOException | InterruptedException error) {
                    throw new java.util.concurrent.CompletionException(error);
                }
            }, background);
        }
        return initializing;
    }

    public Bootstrap directory() throws IOException, InterruptedException {
        try {
            return initialize().get();
        } catch (ExecutionException error) {
            throw new IOException("Bootstrap failed", error.getCause());
        }
    }

    public WriteReceipt put(
            UUID bucketId,
            String key,
            Path source,
            String contentType
    ) throws IOException, InterruptedException {
        return put(bucketId, key, source, contentType, UUID.randomUUID(), null);
    }

    /** Persist operationId before sending if the caller must recover across a process restart. */
    public WriteReceipt put(
            UUID bucketId,
            String key,
            Path source,
            String contentType,
            UUID operationId,
            UUID expectedRevision
    ) throws IOException, InterruptedException {
        Bootstrap directory = directory();
        URI region = directory.endpoint(directory.recommendedRegion());
        var request = HttpRequest.newBuilder(region.resolve(objectPath(bucketId, key)))
                .header("Content-Type", contentType)
                .header("X-Operation-Id", operationId.toString())
                .PUT(HttpRequest.BodyPublishers.ofFile(source));
        if (expectedRevision != null) {
            request.header("X-Expected-Revision", expectedRevision.toString());
        }
        try {
            var response = send(request);
            if (response.statusCode() < 500) {
                require(response, 200, 202, 409);
                return objectMapper.readValue(response.body(), WriteReceipt.class);
            }
            throw new IOException("Temporary upload failure, HTTP " + response.statusCode());
        } catch (HttpFailure permanent) {
            throw permanent;
        } catch (IOException uncertain) {
            try {
                var outcome = status(operationId);
                if (outcome.isPresent()) {
                    return outcome.get();
                }
            } catch (IOException unavailable) {
                uncertain.addSuppressed(unavailable);
            }
            throw new UnknownWrite(operationId, uncertain);
        }
    }

    public Optional<WriteReceipt> status(UUID operationId) throws IOException, InterruptedException {
        var result = send(HttpRequest.newBuilder(center.resolve("/v1/operations/" + operationId)).GET());
        if (result.statusCode() == 404) {
            return Optional.empty();
        }
        require(result, 200);
        return Optional.of(objectMapper.readValue(result.body(), WriteReceipt.class));
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private <T> HttpResponse<T> send(
            HttpRequest.Builder request,
            HttpResponse.BodyHandler<T> bodyHandler
    ) throws IOException, InterruptedException {
        String token = accessTokenProvider.accessToken();
        request.timeout(timeout).setHeader("Authorization", "Bearer " + token);
        var response = httpClient.send(request.build(), bodyHandler);
        if (response.statusCode() == 401) {
            if (response.body() instanceof java.io.InputStream input) {
                input.close();
            }
            accessTokenProvider.invalidate(token);
            request.setHeader("Authorization", "Bearer " + accessTokenProvider.accessToken());
            return httpClient.send(request.build(), bodyHandler);
        }
        return response;
    }

    private static void require(HttpResponse<?> response, int... accepted) throws HttpFailure {
        for (int status : accepted) {
            if (response.statusCode() == status) {
                return;
            }
        }
        throw new HttpFailure(response.statusCode());
    }

    private static void requireSecureOrigin(URI endpoint) {
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !(endpoint.getPath().isEmpty() || endpoint.getPath().equals("/"))) {
            throw new IllegalArgumentException("An HTTPS origin is required");
        }
    }

    private static String objectPath(UUID bucketId, String key) {
        return "/v1/buckets/" + bucketId + "/object?key=" + encode(key);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        background.shutdownNow();
    }
}
