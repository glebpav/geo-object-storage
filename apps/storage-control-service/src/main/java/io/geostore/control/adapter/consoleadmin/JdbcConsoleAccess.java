package io.geostore.control.adapter.consoleadmin;

import io.geostore.control.application.boundary.consoleadmin.ConsoleAccess;
import io.geostore.control.domain.model.BucketCapabilities;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
class JdbcConsoleAccess implements ConsoleAccess {
    private final JdbcClient jdbcClient;

    JdbcConsoleAccess(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Actions forSubject(
        UUID subject,
        UUID bucketId
    ) {
        var system = jdbcClient.sql("SELECT permission_key FROM system_grant WHERE subject_id=?")
                .param(subject).query(String.class).list();
        List<String> roles = bucketId == null ? List.of() : jdbcClient.sql("""
                SELECT role_key FROM bucket_grant WHERE bucket_id=? AND subject_id=?
                """).params(
                    bucketId,
                    subject
                ).query(String.class).list();
        return new Actions(
            system.contains("CREATE_BUCKET"),
            system.contains("MANAGE_POLICY"),
            system.contains("MANAGE_REGIONS"),
            system.contains("MANAGE_ACCOUNTS"),
            BucketCapabilities.from(roles)
        );
    }
}
