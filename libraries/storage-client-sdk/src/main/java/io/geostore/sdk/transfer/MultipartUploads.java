package io.geostore.sdk.transfer;

import io.geostore.sdk.auth.AccessTokenProvider;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class MultipartUploads {
    private final TransferHttp transferHttp;
    private final java.util.function.Function<URI, io.geostore.sdk.routing.RegionSelector.Transfer>
            function;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MultipartUploads(
        HttpClient httpClient,
        AccessTokenProvider accessTokenProvider
    ) {
        this(
            httpClient,
            accessTokenProvider,
            region -> null
        );
    }

    public MultipartUploads(
        HttpClient httpClient,
        AccessTokenProvider accessTokenProvider,
        java.util.function.Function<URI, io.geostore.sdk.routing.RegionSelector.Transfer>
                    function
    ) {
        this.function = function;
        transferHttp = new TransferHttp(
            httpClient,
            accessTokenProvider
        );
    }

    public record Request(
            UUID bucketId,
            String key,
            UUID operationId,
            UUID expectedRevision,
            String contentType) {}

    @FunctionalInterface
    public interface OperationLookup {
        Optional<JsonNode> find(UUID operationId) throws IOException, InterruptedException;
    }

    /** The caller supplies only endpoints from its trusted bootstrap snapshot. */
    public JsonNode put(
        Path source,
        Request request,
        List<URI> trustedRegions,
        int partBytes,
        OperationLookup operationLookup
    )
            throws IOException, InterruptedException {
        if (trustedRegions.isEmpty() || partBytes < 1 || partBytes > 128 * 1024 * 1024) {
            throw new IllegalArgumentException("Missing writable region or invalid multipart size");
        }
        long size = Files.size(source);
        if (size == 0 || 1 + (size - 1) / partBytes > 10_000) {
            throw new IllegalArgumentException(
                    "Use ordinary PUT for an empty file or increase the part size");
        }
        if (size > partBytes && partBytes < 5 * 1024 * 1024) {
            throw new IllegalArgumentException("Nonfinal multipart parts require at least 5 MiB");
        }
        String checksum = digestFile(source);
        IOException last = null;
        for (URI region : trustedRegions.stream().distinct().toList()) {
            // The server also binds this physical attempt to owner, operation and immutable input
            // fingerprint.
            UUID attemptId = UUID.randomUUID();
            UUID sessionId = null;
            URI sessions = region.resolve("/v1/buckets/" + request.bucketId() + "/uploads");
            try (FileChannel file = FileChannel.open(
                source,
                StandardOpenOption.READ
            )) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        if (sessionId == null) {
                            sessionId =
                                    open(
                                        sessions,
                                        request,
                                        size,
                                        checksum,
                                        partBytes,
                                        attemptId
                                    );
                        }
                        URI session = URI.create(sessions + "/" + sessionId);
                        var accepted = readParts(session);
                        int parts = Math.toIntExact(1 + (size - 1) / partBytes);
                        for (int number = 1; number <= parts; number++) {
                            long offset = (long) (number - 1) * partBytes;
                            int count = (int) Math.min(
                                partBytes,
                                size - offset
                            );
                            byte[] bytes = readPart(
                                file,
                                offset,
                                count
                            );
                            String digest = HexFormat.of().formatHex(sha256().digest(bytes));
                            if (accepted.containsKey(number)) {
                                if (!digest.equalsIgnoreCase(accepted.get(number))) {
                                    throw new TransferHttp.StatusException(409);
                                }
                                continue;
                            }
                            try (var transfer = function.apply(region)) {
                                json(
                                    URI.create(session + "/parts/" + number),
                                    "PUT",
                                    bytes,
                                    Map.of(
                                        "Content-Type",
                                        "application/octet-stream",
                                        "X-Part-SHA256",
                                        digest
                                    )
                                );
                                if (transfer != null) transfer.succeeded(bytes.length);
                            }
                        }
                        JsonNode result =
                                json(
                                    URI.create(session + "/complete"),
                                    "POST",
                                    new byte[0],
                                    Map.of(),
                                    true
                                );
                        if (result == null || !result.isObject()) {
                            throw new IOException("Missing multipart publication receipt");
                        }
                        return result;
                    } catch (IOException e) {
                        if (e instanceof TransferHttp.StatusException status
                                && !status.transientFailure()) {
                            throw e;
                        }
                        last = e;
                        // Even a connection failure can occur after the center commits.
                        Optional<JsonNode> known;
                        try {
                            known = operationLookup.find(request.operationId());
                        } catch (IOException lostStatus) {
                            lostStatus.addSuppressed(e);
                            throw new UnknownResult(
                                request.operationId(),
                                lostStatus
                            );
                        }
                        if (known.isPresent()) {
                            return known.get();
                        }
                    }
                }
            }
        }
        throw new UnknownResult(
            request.operationId(),
            last
        );
    }

    public static final class UnknownResult extends IOException {
        private final UUID operationId;

        UnknownResult(
            UUID operationId,
            IOException cause
        ) {
            super(
                "Uncertain multipart result for operation " + operationId,
                cause
            );
            this.operationId = operationId;
        }

        public UUID operationId() {
            return operationId;
        }
    }

    public void abort(
        URI trustedRegion,
        UUID bucketId,
        UUID sessionId
    )
            throws IOException, InterruptedException {
        json(
            trustedRegion.resolve("/v1/buckets/" + bucketId + "/uploads/" + sessionId),
            "DELETE",
            new byte[0],
            Map.of()
        );
    }

    private UUID open(
        URI sessions,
        Request request,
        long size,
        String digest,
        int partBytes,
        UUID attemptId
    )
            throws IOException, InterruptedException {
        var metadata =
                Map.of(
                    "sourceBytes",
                    size,
                    "sourceChecksum",
                    digest,
                    "partBytes",
                    partBytes,
                    "contentType",
                    request.contentType(),
                    "attemptId",
                    attemptId
                );
        Map<String, String> headers = new HashMap<>();
        headers.put(
            "Content-Type",
            "application/json"
        );
        headers.put(
            "X-Operation-Id",
            request.operationId().toString()
        );
        if (request.expectedRevision() != null) {
            headers.put(
                "X-Expected-Revision",
                request.expectedRevision().toString()
            );
        }
        URI url =
                URI.create(
                        sessions
                                + "?key="
                                + URLEncoder.encode(
                                    request.key(),
                                    StandardCharsets.UTF_8
                                ));
        JsonNode reply = json(
            url,
            "POST",
            objectMapper.writeValueAsBytes(metadata),
            headers
        );
        if (reply == null || !reply.path("sessionId").isString()) {
            throw new IOException("Missing multipart session identifier");
        }
        return UUID.fromString(reply.path("sessionId").asString());
    }

    private Map<Integer, String> readParts(URI session) throws IOException, InterruptedException {
        JsonNode reply = json(
            session,
            "GET",
            new byte[0],
            Map.of()
        );
        if (reply == null || !reply.path("parts").isArray()) {
            throw new IOException("Missing multipart manifest");
        }
        Map<Integer, String> accepted = new HashMap<>();
        for (var part : reply.path("parts")) {
            int number = part.path("number").asInt(-1);
            String checksum = part.path("checksum").asString("");
            if (number < 1
                    || !checksum.matches("[a-fA-F0-9]{64}")
                    || accepted.put(
                        number,
                        checksum
                    ) != null) {
                throw new IOException("Invalid multipart manifest");
            }
        }
        return accepted;
    }

    private JsonNode json(
        URI url,
        String method,
        byte[] bytes,
        Map<String, String> headers
    )
            throws IOException, InterruptedException {
        return json(
            url,
            method,
            bytes,
            headers,
            false
        );
    }

    private JsonNode json(
        URI url,
        String method,
        byte[] bytes,
        Map<String, String> headers,
        boolean publication
    )
            throws IOException, InterruptedException {
        var response =
                transferHttp.send(
                    url,
                    method,
                    bytes.length == 0
                                ? BodyPublishers.noBody()
                                : BodyPublishers.ofByteArray(bytes),
                    headers
                );
        try (InputStream body = response.body()) {
            boolean conflict = publication && response.statusCode() == 409;
            if (response.statusCode() / 100 != 2 && !conflict) {
                throw new TransferHttp.StatusException(response.statusCode());
            }
            // A complete 10,000-part manifest fits within this bound.
            byte[] result = body.readNBytes(4 * 1024 * 1024 + 1);
            if (result.length > 4 * 1024 * 1024) {
                throw new IOException("Oversized multipart response");
            }
            JsonNode json = result.length == 0 ? null : objectMapper.readTree(result);
            if (conflict
                    && (json == null || !"CONFLICT".equals(json.path("status").asString("")))) {
                throw new TransferHttp.StatusException(409);
            }
            return json;
        }
    }

    private static byte[] readPart(
        FileChannel file,
        long start,
        int length
    ) throws IOException {
        var bytes = ByteBuffer.allocate(length);
        while (bytes.hasRemaining()) {
            if (file.read(
                bytes,
                start + bytes.position()
            ) < 0) {
                throw new EOFException("Local source was truncated during multipart upload");
            }
        }
        return bytes.array();
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(
                "Missing SHA-256",
                e
            );
        }
    }

    static String digestFile(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = input.read(buffer)) != -1; ) {
                digest.update(
                    buffer,
                    0,
                    n
                );
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
