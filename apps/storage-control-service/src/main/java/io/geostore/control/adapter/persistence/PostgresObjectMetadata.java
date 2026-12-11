package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.ObjectMetadata;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

@Repository
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PostgresObjectMetadata implements ObjectMetadata {
    private final JdbcClient jdbcClient;
    private static final String HEADS =
            """
            FROM object_head h JOIN object_revision r ON r.id=h.current_revision_id
            WHERE h.bucket_id=?
            """;

    public PostgresObjectMetadata(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Metadata stat(
        UUID bucketId,
        UUID subjectId,
        String key
    ) {
        authorize(
            bucketId,
            subjectId,
            false
        );
        return jdbcClient
                .sql(
                        """
                        SELECT h.object_key AS key,r.id AS "revisionId",r.source_size AS "sourceSize",
                               r.content_type AS "contentType",r.checksum,r.published_at AS "publishedAt"
                        """
                                + HEADS
                                + " AND h.object_key=?")
                .params(
                    bucketId,
                    key
                )
                .query(Metadata.class)
                .optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Override
    public Page list(
        UUID bucketId,
        UUID subjectId,
        String prefix,
        String cursor,
        int limit
    ) {
        authorize(
            bucketId,
            subjectId,
            true
        );
        if (limit < 1 || limit > 1000) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Limit must be in [1,1000]"
            );
        }
        String binding = bucketId + "\u0000" + prefix + "\u0000";
        String after = "";
        if (cursor != null) {
            try {
                String decoded =
                        new String(
                            Base64.getUrlDecoder().decode(cursor),
                            StandardCharsets.UTF_8
                        );
                if (!decoded.startsWith(binding) || decoded.length() == binding.length()) {
                    throw new IllegalArgumentException();
                }
                after = decoded.substring(binding.length());
            } catch (IllegalArgumentException invalid) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid cursor"
                );
            }
        }
        var rows =
                jdbcClient
                        .sql(
                                """
                                SELECT h.object_key AS key,r.id AS "revisionId",r.source_size AS "sourceSize",
                                       r.published_at AS "publishedAt"
                                """
                                        + HEADS
                                        + """
                                         AND starts_with(h.object_key,?) AND h.object_key COLLATE "C">?
                                         ORDER BY h.object_key COLLATE "C" LIMIT ?
                                        """)
                        .params(
                            bucketId,
                            prefix,
                            after,
                            limit + 1
                        )
                        .query(Entry.class)
                        .list();
        if (rows.size() <= limit) {
            return new Page(
                rows,
                null
            );
        }
        var items = rows.subList(
            0,
            limit
        );
        String next =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                (binding + items.getLast().key()).getBytes(StandardCharsets.UTF_8));
        return new Page(
            items,
            next
        );
    }

    private void authorize(
        UUID bucketId,
        UUID subjectId,
        boolean listing
    ) {
        var roles =
                jdbcClient
                        .sql("SELECT role_key FROM bucket_grant WHERE bucket_id=? AND subject_id=?")
                        .params(
                            bucketId,
                            subjectId
                        )
                        .query(String.class)
                        .list();
        if (roles.contains("BUCKET_ADMIN")
                || (listing
                        ? roles.contains("LIST")
                        : roles.contains("READER") || roles.contains("EDITOR"))) {
            return;
        }
        throw new AccessDeniedException("Missing bucket permission");
    }
}
