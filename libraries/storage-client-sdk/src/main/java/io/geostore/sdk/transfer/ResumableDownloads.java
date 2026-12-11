package io.geostore.sdk.transfer;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

import io.geostore.sdk.auth.AccessTokenProvider;

import tools.jackson.databind.ObjectMapper;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

public final class ResumableDownloads {
    private final TransferHttp transferHttp;
    private final java.util.function.Function<
                    Candidate, io.geostore.sdk.routing.RegionSelector.Transfer>
            function;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, String> readHeaders;

    public ResumableDownloads(
        HttpClient httpClient,
        AccessTokenProvider accessTokenProvider
    ) {
        this(
            new TransferHttp(
                httpClient,
                accessTokenProvider
            ),
            Map.of(),
            candidate -> null
        );
    }

    ResumableDownloads(
        TransferHttp transferHttp,
        Map<String, String> readHeaders,
        java.util.function.Function<Candidate, io.geostore.sdk.routing.RegionSelector.Transfer>
                    function
    ) {
        this.function = function;
        this.transferHttp = transferHttp;
        this.readHeaders = readHeaders;
    }

    public record Candidate(
            URI objectUrl,
            UUID revisionId,
            long sourceBytes,
            String sourceChecksum,
            UUID representationId,
            String profile,
            long encodedBytes,
            String encodedChecksum) {
        public Candidate {
            Objects.requireNonNull(revisionId);
            Objects.requireNonNull(representationId);
            Objects.requireNonNull(objectUrl);
            profile = profile.toUpperCase(Locale.ROOT);
            if (!profile.equals("NONE") && !profile.equals("GZIP")) {
                throw new IllegalArgumentException("Unsupported storage profile");
            }
            if (sourceBytes < 0 || encodedBytes < 0) {
                throw new IllegalArgumentException("Negative representation length");
            }
            sourceChecksum = validChecksum(sourceChecksum);
            encodedChecksum = validChecksum(encodedChecksum);
            if (profile.equals("NONE")
                    && (sourceBytes != encodedBytes || !sourceChecksum.equals(encodedChecksum))) {
                throw new IllegalArgumentException(
                        "Uncompressed representation differs from the source");
            }
        }

        private static String validChecksum(String hex) {
            if (!hex.matches("[a-fA-F0-9]{64}")) {
                throw new IllegalArgumentException("Invalid SHA-256 in download route");
            }
            return hex.toLowerCase(Locale.ROOT);
        }
    }

    @FunctionalInterface
    public interface RouteResolver {
        /** Resolve only trusted regional endpoints; failed is null on the initial lookup. */
        Candidate resolve(Candidate failed) throws IOException, InterruptedException;
    }

    /** The destination becomes visible only after both representation and source validation. */
    public void downloadTo(
        Path target,
        String objectIdentity,
        RouteResolver routeResolver,
        int rangeBytes
    )
            throws IOException, InterruptedException {
        if (objectIdentity.isBlank() || rangeBytes < 1) {
            throw new IllegalArgumentException("Missing object identity or invalid range size");
        }
        Path destination = target.toAbsolutePath().normalize();
        String nameHash =
                HexFormat.of()
                        .formatHex(
                                MultipartUploads.sha256()
                                        .digest(
                                                destination
                                                        .getFileName()
                                                        .toString()
                                                        .getBytes(StandardCharsets.UTF_8)));
        Path work = destination.resolveSibling(".geo-download-" + nameHash);
        privateDirectory(work);
        try (var lockChannel =
                        FileChannel.open(
                            work.resolve("lock"),
                            CREATE,
                            WRITE,
                            LinkOption.NOFOLLOW_LINKS
                        );
                var lock = lockChannel.tryLock()) {
            if (lock == null) {
                throw new IOException("Another download owns this destination");
            }
            transfer(
                destination,
                work,
                objectIdentity,
                routeResolver,
                rangeBytes
            );
        } catch (OverlappingFileLockException e) {
            throw new IOException(
                "Another download owns this destination",
                e
            );
        }
    }

    private void transfer(
        Path destination,
        Path work,
        String objectIdentity,
        RouteResolver routeResolver,
        int rangeBytes
    )
            throws IOException, InterruptedException {
        Path encoded = work.resolve("encoded");
        Path manifest = work.resolve("progress");
        Path decoded = work.resolve("decoded");
        State state =
                Files.exists(
                    manifest,
                    LinkOption.NOFOLLOW_LINKS
                )
                        ? objectMapper.readValue(
                            Files.readAllBytes(manifest),
                            State.class
                        )
                        : null;
        if (state != null && !state.objectIdentity.equals(objectIdentity)) {
            state = null;
        }
        if (state != null && state.readId != null && !readHeaders.isEmpty()) {
            readHeaders.put(
                "X-Logical-Read-Id",
                state.readId.toString()
            );
            readHeaders.put(
                "X-Read-Origin",
                state.originRegion
            );
        }
        Candidate candidate = routeResolver.resolve(null);
        long offset = resumeOffset(
            work,
            state,
            candidate
        );
        // Re-admit even a fully cached object if the previous invocation stopped before publishing
        // it.
        if (offset == candidate.encodedBytes && offset > 0) {
            offset--;
        }
        boolean refreshed = false;
        save(
            work,
            new State(
                objectIdentity,
                candidate,
                offset
            )
        );
        while (true) {
            try {
                offset = nextRange(
                    work,
                    objectIdentity,
                    candidate,
                    offset,
                    rangeBytes
                );
            } catch (IOException failure) {
                if (refreshed
                        || (failure instanceof TransferHttp.StatusException status
                                && !status.transientFailure()
                                && !status.requiresNewRoute())) {
                    throw failure;
                }
                refreshed = true;
                Candidate next = routeResolver.resolve(candidate);
                offset = resumeOffset(
                    work,
                    new State(
                        objectIdentity,
                        candidate,
                        offset
                    ),
                    next
                );
                candidate = next;
                save(
                    work,
                    new State(
                        objectIdentity,
                        candidate,
                        offset
                    )
                );
                continue;
            }
            if (offset == candidate.encodedBytes) {
                break;
            }
        }
        if (!MultipartUploads.digestFile(encoded).equals(candidate.encodedChecksum)) {
            Files.deleteIfExists(manifest);
            throw new IOException("Downloaded representation checksum mismatch");
        }
        if (candidate.profile.equals("NONE")) {
            Files.move(
                encoded,
                destination,
                ATOMIC_MOVE,
                REPLACE_EXISTING
            );
        } else {
            try {
                decode(
                    encoded,
                    decoded,
                    candidate
                );
                Files.move(
                    decoded,
                    destination,
                    ATOMIC_MOVE,
                    REPLACE_EXISTING
                );
            } catch (IOException e) {
                Files.deleteIfExists(manifest);
                throw e;
            } finally {
                Files.deleteIfExists(decoded);
            }
            Files.deleteIfExists(encoded);
        }
        Files.deleteIfExists(manifest);
    }

    private long resumeOffset(
        Path work,
        State state,
        Candidate candidate
    ) throws IOException {
        if (state == null) {
            return 0;
        }
        if (!state.revisionId.equals(candidate.revisionId)
                || state.sourceBytes != candidate.sourceBytes
                || !state.sourceChecksum.equals(candidate.sourceChecksum)) {
            Files.deleteIfExists(work.resolve("progress"));
            throw new IOException("Object revision changed during download");
        }
        Path encoded = work.resolve("encoded");
        if (state.offset < 0
                || state.offset > candidate.encodedBytes
                || state.encodedBytes != candidate.encodedBytes
                || !state.profile.equals(candidate.profile)
                || !state.encodedChecksum.equals(candidate.encodedChecksum)
                || !Files.isRegularFile(
                    encoded,
                    LinkOption.NOFOLLOW_LINKS
                )
                || Files.size(encoded) < state.offset) {
            return 0;
        }
        return state.offset;
    }

    private long nextRange(
        Path work,
        String identity,
        Candidate candidate,
        long offset,
        int rangeBytes
    )
            throws IOException, InterruptedException {
        long requested = Math.min(
            rangeBytes,
            candidate.encodedBytes - offset
        );
        Map<String, String> headers = new HashMap<>(readHeaders);
        headers.put(
            "Accept-Encoding",
            "identity"
        );
        headers.put(
            "X-Expected-Revision",
            candidate.revisionId.toString()
        );
        headers.put(
            "X-Expected-Representation",
            candidate.representationId.toString()
        );
        headers.put(
            "X-Expected-Encoded-Checksum",
            candidate.encodedChecksum
        );
        long end = offset + requested - 1;
        if (requested > 0) {
            headers.put(
                "Range",
                "bytes=" + offset + "-" + end
            );
        }
        try (var measurement = function.apply(candidate)) {
            var reply =
                    transferHttp.send(
                        candidate.objectUrl,
                        "GET",
                        BodyPublishers.noBody(),
                        headers
                    );
            try (var raw = reply.body();
                    var body =
                            new java.io.FilterInputStream(raw) {
                                @Override
                                public int read(
                                    byte[] bytes,
                                    int off,
                                    int len
                                ) throws IOException {
                                    int result = super.read(
                                        bytes,
                                        off,
                                        len
                                    );
                                    if (result > 0 && measurement != null) measurement.firstByte();
                                    return result;
                                }
                            }) {
                boolean full = reply.statusCode() == 200;
                if (!full && reply.statusCode() != 206) {
                    throw new TransferHttp.StatusException(reply.statusCode());
                }
                HttpHeaders response = reply.headers();
                requireHeader(
                    response,
                    "X-Storage-Response",
                    "data"
                );
                requireHeader(
                    response,
                    "X-Revision-Id",
                    candidate.revisionId.toString()
                );
                requireHeader(
                    response,
                    "X-Representation-Id",
                    candidate.representationId.toString()
                );
                requireHeader(
                    response,
                    "X-Profile",
                    candidate.profile
                );
                requireHeader(
                    response,
                    "X-Source-Size",
                    Long.toString(candidate.sourceBytes)
                );
                requireHeader(
                    response,
                    "X-Checksum",
                    candidate.sourceChecksum
                );
                requireHeader(
                    response,
                    "X-Encoded-Checksum",
                    candidate.encodedChecksum
                );
                requireHeader(
                    response,
                    "X-Encoded-Length",
                    Long.toString(candidate.encodedBytes)
                );
                if (!response.firstValue("Content-Encoding")
                        .orElse("identity")
                        .equalsIgnoreCase("identity")) {
                    throw new IOException("Unsupported HTTP content transformation");
                }
                if (!full) {
                    requireHeader(
                        response,
                        "Content-Range",
                        "bytes " + offset + "-" + end + "/" + candidate.encodedBytes
                    );
                }
                Path encoded = work.resolve("encoded");
                // A full response may fail halfway. Preserve previous verified ranges in that case.
                Path outputPath = full ? work.resolve("complete") : encoded;
                try (var output =
                        FileChannel.open(
                            outputPath,
                            CREATE,
                            WRITE,
                            LinkOption.NOFOLLOW_LINKS
                        )) {
                    long start = full ? 0 : offset;
                    long count = full ? candidate.encodedBytes : requested;
                    output.truncate(start).position(start);
                    copyExactly(
                        body,
                        output,
                        count
                    );
                    output.force(true);
                }
                if (full) {
                    Files.move(
                        outputPath,
                        encoded,
                        ATOMIC_MOVE,
                        REPLACE_EXISTING
                    );
                }
                long next = full ? candidate.encodedBytes : end + 1;
                save(
                    work,
                    new State(
                        identity,
                        candidate,
                        next
                    )
                );
                if (measurement != null)
                    measurement.succeeded(full ? candidate.encodedBytes : requested);
                return next;
            }
        }
    }

    private static void requireHeader(
        HttpHeaders headers,
        String name,
        String expected
    )
            throws IOException {
        if (!headers.firstValue(name).orElse("").equalsIgnoreCase(expected)) {
            throw new IOException("Unexpected or missing download header " + name);
        }
    }

    private static void copyExactly(
        InputStream input,
        FileChannel output,
        long count
    )
            throws IOException {
        byte[] buffer = new byte[64 * 1024];
        for (long remaining = count; remaining > 0; ) {
            int n = input.read(
                buffer,
                0,
                (int) Math.min(
                    remaining,
                    buffer.length
                )
            );
            if (n < 0) {
                throw new EOFException("Truncated representation");
            }
            var chunk = ByteBuffer.wrap(
                buffer,
                0,
                n
            );
            while (chunk.hasRemaining()) {
                output.write(chunk);
            }
            remaining -= n;
        }
        if (input.read() != -1) {
            throw new IOException("Representation exceeds its advertised length");
        }
    }

    private static void decode(
        Path encoded,
        Path decoded,
        Candidate candidate
    ) throws IOException {
        var digest = MultipartUploads.sha256();
        try (InputStream file = Files.newInputStream(encoded);
                var gzip = new GZIPInputStream(file);
                var source = new DigestInputStream(
                    gzip,
                    digest
                );
                var output =
                        FileChannel.open(
                            decoded,
                            CREATE,
                            WRITE,
                            TRUNCATE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS
                        )) {
            copyExactly(
                source,
                output,
                candidate.sourceBytes
            );
            output.force(true);
        }
        if (!HexFormat.of().formatHex(digest.digest()).equals(candidate.sourceChecksum)) {
            throw new IOException("Decoded source checksum mismatch");
        }
    }

    private static void privateDirectory(Path path) throws IOException {
        try {
            if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.createDirectory(
                    path,
                    PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------"))
                );
            } else {
                Files.createDirectory(path);
            }
        } catch (FileAlreadyExistsException e) {
            if (!Files.isDirectory(
                path,
                LinkOption.NOFOLLOW_LINKS
            )) {
                throw e;
            }
            if (path.getFileSystem().supportedFileAttributeViews().contains("posix")
                    && !Files.getPosixFilePermissions(path)
                            .equals(PosixFilePermissions.fromString("rwx------"))) {
                throw new IOException(
                        "Download workspace must be readable and writable only by its owner");
            }
        }
    }

    private void save(
        Path work,
        State state
    ) throws IOException {
        Path staging = work.resolve("progress.tmp");
        try (var channel =
                FileChannel.open(
                    staging,
                    CREATE,
                    TRUNCATE_EXISTING,
                    WRITE,
                    LinkOption.NOFOLLOW_LINKS
                )) {
            tools.jackson.databind.node.ObjectNode durable = objectMapper.valueToTree(state);
            if (readHeaders.containsKey("X-Logical-Read-Id")) {
                durable.put(
                    "readId",
                    readHeaders.get("X-Logical-Read-Id")
                );
                durable.put(
                    "originRegion",
                    readHeaders.get("X-Read-Origin")
                );
            }
            var bytes = ByteBuffer.wrap(objectMapper.writeValueAsBytes(durable));
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
        Files.move(
            staging,
            work.resolve("progress"),
            ATOMIC_MOVE,
            REPLACE_EXISTING
        );
    }

    private record State(
            String objectIdentity,
            UUID revisionId,
            long sourceBytes,
            String sourceChecksum,
            UUID representationId,
            String profile,
            long encodedBytes,
            String encodedChecksum,
            long offset,
            UUID readId,
            String originRegion) {
        State(
            String objectIdentity,
            Candidate candidate,
            long offset
        ) {
            this(
                objectIdentity,
                candidate.revisionId,
                candidate.sourceBytes,
                candidate.sourceChecksum,
                candidate.representationId,
                candidate.profile,
                candidate.encodedBytes,
                candidate.encodedChecksum,
                offset,
                null,
                null
            );
        }
    }
}
