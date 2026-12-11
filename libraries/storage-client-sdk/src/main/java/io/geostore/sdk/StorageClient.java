package io.geostore.sdk;

import io.geostore.sdk.auth.AccessTokenProvider;
import io.geostore.sdk.routing.RegionSelector;

import tools.jackson.databind.ObjectMapper;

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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Thread-safe client. A caller supplying its HTTP client retains ownership of that client. */
public final class StorageClient implements AutoCloseable {
    public record WriteReceipt(
            UUID operationId,
            UUID revisionId,
            String status,
            UUID actualRevision,
            UUID expectedRevision,
            UUID representationId) {}

    public record Region(
        String id,
        URI endpoint
    ) {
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
            int probeBytes,
            Long probeBudgetBytes,
            Long budgetWindowMs,
            Long routingVersion) {
        public Bootstrap {
            regions = List.copyOf(regions);
            // Older directories carry freshness and pauses but no explicit traffic allowance.
            if (probeBudgetBytes == null || budgetWindowMs == null) {
                probeBudgetBytes = 0L;
                budgetWindowMs = 60_000L;
            }
            if (routingVersion == null) routingVersion = 0L;
        }

        public URI endpoint(String id) throws IOException {
            return regions.stream()
                    .filter(region -> region.id().equals(id))
                    .findFirst()
                    .orElseThrow(() -> new IOException("Region outside bootstrap directory"))
                    .endpoint();
        }
    }

    public static final class UnknownWrite extends IOException {
        private final UUID operationId;

        UnknownWrite(
            UUID operationId,
            IOException cause
        ) {
            super(
                "Write outcome is unknown for operation " + operationId,
                cause
            );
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
    private final RegionSelector regionSelector = new RegionSelector();
    private final java.util.concurrent.atomic.AtomicLong lastRefresh =
            new java.util.concurrent.atomic.AtomicLong();
    private CompletableFuture<Bootstrap> initializing;
    private volatile Bootstrap cachedDirectory;
    private long networkGeneration;

    public StorageClient(
        URI center,
        String regionHint,
        HttpClient httpClient,
        AccessTokenProvider accessTokenProvider,
        Duration timeout
    ) {
        requireSecureOrigin(center);
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER
                || timeout.isZero()
                || timeout.isNegative()) {
            throw new IllegalArgumentException(
                    "A positive timeout and disabled HTTP redirects are required");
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
            long generation = networkGeneration;
            initializing =
                    CompletableFuture.supplyAsync(
                        () -> {
                                var uri =
                                        center.resolve(
                                                "/v1/bootstrap"
                                                        + (regionHint == null
                                                                ? ""
                                                                : "?regionHint="
                                                                        + encode(regionHint)));
                                try {
                                    var response = send(HttpRequest.newBuilder(uri).GET());
                                    require(
                                        response,
                                        200
                                    );
                                    Bootstrap bootstrap =
                                            objectMapper.readValue(
                                                response.body(),
                                                Bootstrap.class
                                            );
                                    synchronized (this) {
                                        if (generation != networkGeneration) return bootstrap;
                                        regionSelector.configure(
                                            Duration.ofMillis(bootstrap.freshnessMs()),
                                            Duration.ofMillis(bootstrap.minProbePauseMs()),
                                            bootstrap.probeBytes(),
                                            bootstrap.probeBudgetBytes(),
                                            Duration.ofMillis(
                                                        Math.max(
                                                            1,
                                                            bootstrap.budgetWindowMs()
                                                        ))
                                        );
                                        lastRefresh.set(System.nanoTime());
                                        cachedDirectory = bootstrap;
                                    }
                                    return bootstrap;
                                } catch (IOException | InterruptedException error) {
                                    throw new java.util.concurrent.CompletionException(error);
                                }
                            },
                        background
                    );
        }
        return initializing;
    }

    public Bootstrap directory() throws IOException, InterruptedException {
        try {
            var state = cachedDirectory;
            if (state == null) state = initialize().get();
            long last = lastRefresh.get();
            long now = System.nanoTime();
            if (now - last > Duration.ofMillis(Math.max(
                1000,
                state.freshnessMs()
            )).toNanos()
                    && lastRefresh.compareAndSet(
                        last,
                        now
                    )) {
                synchronized (this) {
                    if (initializing == null || initializing.isDone()) {
                        initializing = null;
                        initialize();
                    }
                }
            }
            return state;
        } catch (ExecutionException error) {
            throw new IOException(
                "Bootstrap failed",
                error.getCause()
            );
        }
    }

    public WriteReceipt put(
        UUID bucketId,
        String key,
        Path source,
        String contentType
    )
            throws IOException, InterruptedException {
        return put(
            bucketId,
            key,
            source,
            contentType,
            UUID.randomUUID(),
            null
        );
    }

    /** Persist operationId before sending if the caller must recover across a process restart. */
    public WriteReceipt put(
        UUID bucketId,
        String key,
        Path source,
        String contentType,
        UUID operationId,
        UUID expectedRevision
    )
            throws IOException, InterruptedException {
        Bootstrap directory = directory();
        long size = java.nio.file.Files.size(source);
        var eligible = directory.regions().stream().map(Region::id).toList();
        String selected =
                regionSelector.chooseUpload(
                    eligible,
                    directory.recommendedRegion(),
                    size
                );
        URI region = directory.endpoint(selected);
        if (size >= 16L * 1024 * 1024) {
            var endpoints = new java.util.ArrayList<URI>();
            endpoints.add(region);
            directory.regions().stream()
                    .map(Region::endpoint)
                    .filter(uri -> !uri.equals(region))
                    .forEach(endpoints::add);
            var uploads =
                    new io.geostore.sdk.transfer.MultipartUploads(
                        httpClient,
                        accessTokenProvider,
                        endpoint -> {
                                String id =
                                        directory.regions().stream()
                                                .filter(item -> item.endpoint().equals(endpoint))
                                                .map(Region::id)
                                                .findFirst()
                                                .orElseThrow();
                                return regionSelector.begin(
                                    RegionSelector.Direction.UPLOAD,
                                    id
                                );
                            }
                    );
            int partBytes = (int) Math.max(
                8L * 1024 * 1024,
                Math.ceilDiv(
                    size,
                    10000L
                )
            );
            if (size > 128L * 1024 * 1024 * 10000L) {
                throw new IOException("Source exceeds supported multipart limit");
            }
            var upload =
                    new io.geostore.sdk.transfer.MultipartUploads.Request(
                        bucketId,
                        key,
                        operationId,
                        expectedRevision,
                        contentType
                    );
            try {
                var receipt =
                        uploads.put(
                            source,
                            upload,
                            endpoints,
                            partBytes,
                            id -> status(id).map(value -> objectMapper.valueToTree(value))
                        );
                WriteReceipt publication = objectMapper.treeToValue(
                    receipt,
                    WriteReceipt.class
                );
                if ("SUCCEEDED".equals(publication.status())
                        || "PENDING".equals(publication.status())) {
                    probe(
                        directory,
                        bucketId,
                        eligible
                    );
                }
                return await(publication);
            } catch (io.geostore.sdk.transfer.MultipartUploads.UnknownResult unknown) {
                throw new UnknownWrite(
                    operationId,
                    unknown
                );
            }
        }
        var request =
                HttpRequest.newBuilder(region.resolve(objectPath(
                    bucketId,
                    key
                )))
                        .header(
                            "Content-Type",
                            contentType
                        )
                        .header(
                            "X-Operation-Id",
                            operationId.toString()
                        )
                        .PUT(HttpRequest.BodyPublishers.ofFile(source));
        if (expectedRevision != null) {
            request.header(
                "X-Expected-Revision",
                expectedRevision.toString()
            );
        }
        try (var transfer = regionSelector.begin(
            RegionSelector.Direction.UPLOAD,
            selected
        )) {
            var response = send(request);
            if (response.statusCode() < 500) {
                require(
                    response,
                    200,
                    202,
                    409
                );
                var receipt = objectMapper.readValue(
                    response.body(),
                    WriteReceipt.class
                );
                if ("SUCCEEDED".equals(receipt.status()) || "PENDING".equals(receipt.status())) {
                    transfer.succeeded(size);
                    probe(
                        directory,
                        bucketId,
                        eligible
                    );
                }
                return await(receipt);
            }
            throw new IOException("Temporary upload failure, HTTP " + response.statusCode());
        } catch (HttpFailure permanent) {
            throw permanent;
        } catch (IOException uncertain) {
            try {
                var outcome = status(operationId);
                if (outcome.isPresent()) {
                    return await(outcome.get());
                }
            } catch (IOException unavailable) {
                uncertain.addSuppressed(unavailable);
            }
            throw new UnknownWrite(
                operationId,
                uncertain
            );
        }
    }

    public record TemporaryLink(URI url, java.time.Instant expiresAt, UUID revisionId) {
        @Override
        public String toString() {
            return "TemporaryLink[expiresAt=" + expiresAt + ", revisionId=" + revisionId + "]";
        }
    }

    public TemporaryLink issueDownloadLink(
            UUID bucketId,
            String key,
            Duration lifetime
    ) throws IOException, InterruptedException {
        if (lifetime == null || lifetime.toSeconds() <= 0) {
            throw new IllegalArgumentException("A link must be valid for at least one second");
        }
        var address = center.resolve("/v1/buckets/" + bucketId + "/links?key=" + encode(key));
        var body = objectMapper.writeValueAsBytes(java.util.Map.of(
                "ttlSeconds",
                lifetime.toSeconds()
        ));
        var response = send(HttpRequest.newBuilder(address)
                .header(
                        "Content-Type",
                        "application/json"
                )
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
        require(
                response,
                201
        );
        return objectMapper.readValue(
                response.body(),
                TemporaryLink.class
        );
    }

    public WriteReceipt delete(
        UUID bucketId,
        String key,
        UUID operationId,
        UUID expectedRevision
    )
            throws IOException, InterruptedException {
        var request =
                HttpRequest.newBuilder(center.resolve(objectPath(
                    bucketId,
                    key
                )))
                        .DELETE()
                        .header(
                            "X-Operation-Id",
                            operationId.toString()
                        );
        if (expectedRevision != null) {
            request.header(
                "X-Expected-Revision",
                expectedRevision.toString()
            );
        }
        try {
            var response = send(request);
            require(
                response,
                200,
                202,
                409
            );
            return await(objectMapper.readValue(
                response.body(),
                WriteReceipt.class
            ));
        } catch (HttpFailure failure) {
            if (failure.status() < 500) {
                throw failure;
            }
            throw new UnknownWrite(
                operationId,
                failure
            );
        } catch (IOException uncertain) {
            throw new UnknownWrite(
                operationId,
                uncertain
            );
        }
    }

    private WriteReceipt await(WriteReceipt receipt) throws InterruptedException {
        long remaining = timeout.toNanos();
        long started = System.nanoTime();
        while ("PENDING".equals(receipt.status()) && System.nanoTime() - started < remaining) {
            Thread.sleep(Math.min(
                200,
                Math.max(
                    1,
                    timeout.toMillis()
                )
            ));
            try {
                receipt = status(receipt.operationId()).orElse(receipt);
            } catch (IOException unavailable) {
                return receipt;
            }
        }
        return receipt;
    }

    public Optional<WriteReceipt> status(UUID operationId)
            throws IOException, InterruptedException {
        var result =
                send(HttpRequest.newBuilder(center.resolve("/v1/operations/" + operationId)).GET());
        if (result.statusCode() == 404) {
            return Optional.empty();
        }
        require(
            result,
            200
        );
        return Optional.of(objectMapper.readValue(
            result.body(),
            WriteReceipt.class
        ));
    }

    public record Metadata(
            String key,
            UUID revisionId,
            long sourceSize,
            String contentType,
            String checksum,
            java.time.Instant publishedAt) {}

    public record Entry(
            String key, UUID revisionId, long sourceSize, java.time.Instant publishedAt) {}

    public record Page(List<Entry> items, String nextCursor) {}

    public record Download(
            UUID revisionId, long sourceSize, String checksum, java.io.InputStream input)
            implements AutoCloseable {
        @Override
        public void close() throws IOException {
            input.close();
        }
    }

    public Metadata stat(
        UUID bucketId,
        String key
    ) throws IOException, InterruptedException {
        URI uri = center.resolve("/v1/buckets/" + bucketId + "/metadata?key=" + encode(key));
        var result = send(HttpRequest.newBuilder(uri).GET());
        require(
            result,
            200
        );
        return objectMapper.readValue(
            result.body(),
            Metadata.class
        );
    }

    public Page list(
        UUID bucketId,
        String prefix,
        String cursor,
        int limit
    )
            throws IOException, InterruptedException {
        URI uri =
                center.resolve(
                        "/v1/buckets/"
                                + bucketId
                                + "/objects?prefix="
                                + encode(prefix)
                                + "&limit="
                                + limit
                                + (cursor == null ? "" : "&cursor=" + encode(cursor)));
        var result = send(HttpRequest.newBuilder(uri).GET());
        require(
            result,
            200
        );
        return objectMapper.readValue(
            result.body(),
            Page.class
        );
    }

    public Download get(
        UUID bucketId,
        String key
    ) throws IOException, InterruptedException {
        var bootstrap = directory();
        String origin = bootstrap.recommendedRegion();
        String path = objectPath(
            bucketId,
            key
        );
        UUID logicalRead = UUID.randomUUID();
        String admittedOrigin = null;
        IOException last = null;
        for (boolean refresh : List.of(
            false,
            true
        )) {
            var pending = new java.util.ArrayDeque<String>();
            var visited = new java.util.HashSet<String>();
            pending.add(origin);
            while (!pending.isEmpty()) {
                String candidate = pending.removeFirst();
                if (!visited.add(candidate)) {
                    continue;
                }
                String query = refresh && candidate.equals(origin) ? "&refresh=true" : "";
                URI uri = bootstrap.endpoint(candidate).resolve(path + query);
                var request =
                        HttpRequest.newBuilder(uri)
                                .header(
                                    "X-Logical-Read-Id",
                                    logicalRead.toString()
                                )
                                .header(
                                    "X-Read-Origin",
                                    admittedOrigin == null ? candidate : admittedOrigin
                                )
                                .GET();
                var transfer = regionSelector.begin(
                    RegionSelector.Direction.DOWNLOAD,
                    candidate
                );
                HttpResponse<java.io.InputStream> response;
                try {
                    response = send(
                        request,
                        HttpResponse.BodyHandlers.ofInputStream()
                    );
                } catch (IOException failure) {
                    transfer.close();
                    last = failure;
                    if (candidate.equals(origin))
                        bootstrap.regions().stream()
                                .map(Region::id)
                                .filter(id -> !visited.contains(id))
                                .forEach(pending::add);
                    continue;
                } catch (InterruptedException | RuntimeException failure) {
                    transfer.close();
                    throw failure;
                }
                var body = response.body();
                if (response.statusCode() == 200
                        && response.headers()
                                .firstValue("X-Storage-Response")
                                .orElse("")
                                .equals("data")) {
                    try {
                        var headers = response.headers();
                        String profile = headers.firstValue("X-Profile").orElseThrow();
                        if (!profile.equals("NONE") && !profile.equals("GZIP")) {
                            throw new IOException("Unsupported storage profile " + profile);
                        }
                        var wire =
                                measured(
                                    body,
                                    transfer,
                                    Long.parseLong(
                                                headers.firstValue("X-Encoded-Length")
                                                        .orElseThrow())
                                );
                        var decoded =
                                profile.equals("GZIP")
                                        ? new java.util.zip.GZIPInputStream(wire)
                                        : wire;
                        return new Download(
                            UUID.fromString(headers.firstValue("X-Revision-Id").orElseThrow()),
                            Long.parseLong(headers.firstValue("X-Source-Size").orElseThrow()),
                            headers.firstValue("X-Checksum").orElseThrow(),
                            decoded
                        );
                    } catch (IOException | RuntimeException invalid) {
                        transfer.close();
                        body.close();
                        throw invalid;
                    }
                }
                transfer.close();
                try (body) {
                    if (response.statusCode() == 409 || response.statusCode() >= 500) {
                        last = new HttpFailure(response.statusCode());
                        if (candidate.equals(origin))
                            bootstrap.regions().stream()
                                    .map(Region::id)
                                    .filter(id -> !visited.contains(id))
                                    .forEach(pending::add);
                        continue;
                    }
                    require(
                        response,
                        200
                    );
                    if (!response.headers()
                            .firstValue("X-Storage-Response")
                            .orElse("")
                            .equals("route")) {
                        throw new IOException("Invalid routing response");
                    }
                    if (admittedOrigin == null) admittedOrigin = candidate;
                    var candidates = new java.util.LinkedHashMap<String, Long>();
                    for (var replica : objectMapper.readTree(body).path("replicas")) {
                        String region = replica.path("regionId").asString();
                        if (bootstrap.regions().stream()
                                .anyMatch(known -> known.id().equals(region))) {
                            candidates.put(
                                region,
                                replica.path("encodedLength").asLong()
                            );
                        }
                    }
                    if (!candidates.isEmpty()) {
                        String first =
                                regionSelector.chooseDownload(
                                    candidates,
                                    bootstrap.regions().stream().map(Region::id).toList()
                                );
                        pending.add(first);
                        bootstrap.regions().stream().map(Region::id)
                                .filter(candidates::containsKey)
                                .filter(id -> !id.equals(first))
                                .forEach(pending::add);
                    }
                }
            }
        }
        throw last == null ? new IOException("No serving copy for object") : last;
    }

    public void downloadTo(
        UUID bucketId,
        String key,
        Path target
    )
            throws IOException, InterruptedException {
        var bootstrap = directory();
        var endpoints = new java.util.LinkedHashMap<String, URI>();
        endpoints.put(
            bootstrap.recommendedRegion(),
            bootstrap.endpoint(bootstrap.recommendedRegion())
        );
        bootstrap.regions().forEach(region -> endpoints.put(
            region.id(),
            region.endpoint()
        ));
        new io.geostore.sdk.transfer.RegionalDownloads(
            httpClient,
            accessTokenProvider,
            regionSelector
        )
                .downloadTo(
                    target,
                    bucketId,
                    key,
                    endpoints,
                    List.copyOf(endpoints.keySet()),
                    8 * 1024 * 1024
                );
    }

    public URI issueLink(
        UUID bucketId,
        String key,
        Duration ttl
    )
            throws IOException, InterruptedException {
        URI endpoint = center.resolve("/v1/buckets/" + bucketId + "/links?key=" + encode(key));
        var response =
                send(
                        HttpRequest.newBuilder(endpoint)
                                .header(
                                    "Content-Type",
                                    "application/json"
                                )
                                .POST(
                                        HttpRequest.BodyPublishers.ofByteArray(
                                                objectMapper.writeValueAsBytes(
                                                        Map.of(
                                                            "ttlSeconds",
                                                            ttl.toSeconds()
                                                        )))));
        require(
            response,
            200,
            201
        );
        return URI.create(objectMapper.readTree(response.body()).path("url").asString());
    }

    public void networkChanged() {
        regionSelector.networkChanged();
        synchronized (this) {
            networkGeneration++;
            cachedDirectory = null;
            initializing = null;
            initialize();
        }
    }

    private void probe(
        Bootstrap directory,
        UUID bucketId,
        List<String> eligible
    ) {
        regionSelector.probeAfterTransfer(
            eligible,
            (candidate, bytes) -> {
                    URI url =
                            directory
                                    .endpoint(candidate)
                                    .resolve("/v1/buckets/" + bucketId + "/probes");
                    String token = accessTokenProvider.accessToken();
                    var request =
                            HttpRequest.newBuilder(url)
                                    .timeout(timeout)
                                    .header(
                                        "Authorization",
                                        "Bearer " + token
                                    )
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[bytes]))
                                    .build();
                    var response = httpClient.send(
                        request,
                        HttpResponse.BodyHandlers.discarding()
                    );
                    // A rejected probe consumes its byte budget. The next permitted probe can
                    // refresh the token.
                    if (response.statusCode() == 401) accessTokenProvider.invalidate(token);
                    require(
                        response,
                        204
                    );
                }
        );
    }

    private java.io.InputStream measured(
        java.io.InputStream input,
        RegionSelector.Transfer transfer,
        long expected
    ) {
        return new java.io.FilterInputStream(input) {
            long count;

            private int observed(int read) {
                if (read > 0 && count == 0) transfer.firstByte();
                if (read < 0 || (count += read) == expected) {
                    if (count == expected) {
                        transfer.succeeded(count);
                    } else {
                        transfer.close();
                    }
                }
                return read;
            }

            public int read() throws IOException {
                int result = in.read();
                observed(result < 0 ? -1 : 1);
                return result;
            }

            public int read(
                byte[] buffer,
                int offset,
                int length
            ) throws IOException {
                return observed(in.read(
                    buffer,
                    offset,
                    length
                ));
            }

            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    transfer.close();
                }
            }
        };
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return send(
            request,
            HttpResponse.BodyHandlers.ofByteArray()
        );
    }

    private <T> HttpResponse<T> send(
        HttpRequest.Builder request,
        HttpResponse.BodyHandler<T> bodyHandler
    )
            throws IOException, InterruptedException {
        String token = accessTokenProvider.accessToken();
        request.timeout(timeout).setHeader(
            "Authorization",
            "Bearer " + token
        );
        var response = httpClient.send(
            request.build(),
            bodyHandler
        );
        if (response.statusCode() == 401) {
            if (response.body() instanceof java.io.InputStream input) {
                input.close();
            }
            accessTokenProvider.invalidate(token);
            request.setHeader(
                "Authorization",
                "Bearer " + accessTokenProvider.accessToken()
            );
            return httpClient.send(
                request.build(),
                bodyHandler
            );
        }
        return response;
    }

    private static void require(
        HttpResponse<?> response,
        int... accepted
    ) throws HttpFailure {
        for (int status : accepted) {
            if (response.statusCode() == status) {
                return;
            }
        }
        throw new HttpFailure(response.statusCode());
    }

    private static void requireSecureOrigin(URI endpoint) {
        if (!"https".equalsIgnoreCase(endpoint.getScheme())
                || endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null
                || endpoint.getFragment() != null
                || !(endpoint.getPath().isEmpty() || endpoint.getPath().equals("/"))) {
            throw new IllegalArgumentException("An HTTPS origin is required");
        }
    }

    private static String objectPath(
        UUID bucketId,
        String key
    ) {
        return "/v1/buckets/" + bucketId + "/object?key=" + encode(key);
    }

    private static String encode(String value) {
        return URLEncoder.encode(
            value,
            StandardCharsets.UTF_8
        );
    }

    @Override
    public void close() {
        regionSelector.close();
        background.shutdownNow();
    }
}
