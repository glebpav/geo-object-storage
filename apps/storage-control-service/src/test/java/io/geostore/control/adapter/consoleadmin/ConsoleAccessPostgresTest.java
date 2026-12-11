package io.geostore.control.adapter.consoleadmin;

import io.geostore.control.ControlPostgresFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class ConsoleAccessPostgresTest {
    @Test
    void readerAndShareAreIndependentAndSystemRolesDoNotExposeContents() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var jdbcClient = fixture.jdbcClient;
            var access = new JdbcConsoleAccess(jdbcClient);
            var actor = UUID.randomUUID();
            var bucket = UUID.randomUUID();
            jdbcClient.sql("""
                    INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision)
                    VALUES (?,'fixture',?,?,now(),1)
                    """).params(
                        bucket,
                        actor,
                        UUID.randomUUID()
                    ).update();
            jdbcClient.sql("INSERT INTO system_grant VALUES (?,'MANAGE_POLICY')").param(actor).update();
            jdbcClient.sql("INSERT INTO bucket_grant VALUES (?,?,'READER')").params(
                bucket,
                actor
            ).update();
            var reader = access.forSubject(
                actor,
                bucket
            );
            assertThat(reader.managePolicies()).isTrue();
            assertThat(reader.manageAccounts()).isFalse();
            assertThat(reader.bucket().readObjects()).isTrue();
            assertThat(reader.bucket().shareObjects()).isFalse();
            jdbcClient.sql("INSERT INTO bucket_grant VALUES (?,?,'SHARE')").params(
                bucket,
                actor
            ).update();
            assertThat(access.forSubject(
                actor,
                bucket
            ).bucket().shareObjects()).isTrue();
            jdbcClient.sql("DELETE FROM bucket_grant WHERE role_key='READER'").update();
            var shareOnly = access.forSubject(
                actor,
                bucket
            ).bucket();
            assertThat(shareOnly.shareObjects()).isFalse();
            assertThat(shareOnly.readObjects()).isFalse();
        }
    }
}
