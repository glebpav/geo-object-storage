package io.geostore.control.adapter.scheduling;

import io.geostore.control.ControlPostgresFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class EvaluationDeliveryUpgradeTest {
    @Test
    void upgradesDuplicatedLegacyJobsWithoutLosingPendingWorkOrCatalogEvents() throws Exception {
        try (var fixture = new ControlPostgresFixture(
                "001-region",
                "002-access",
                "003-publication"
        )) {
            var sql = fixture.jdbcClient;
            sql.sql("""
                    INSERT INTO outbox(id,destination,partition_key,payload,created_at,published_at) VALUES
                        (gen_random_uuid(),'model.jobs','pending','sent',now()-interval '2 days',now()-interval '1 day'),
                        (gen_random_uuid(),'model.jobs','pending','pending',now(),null),
                        (gen_random_uuid(),'model.jobs','sent','older',now()-interval '2 days',now()-interval '1 day'),
                        (gen_random_uuid(),'model.jobs','sent','latest',now()-interval '1 hour',now()),
                        (gen_random_uuid(),'catalog.events','pending','first',now(),null),
                        (gen_random_uuid(),'catalog.events','pending','second',now(),null)
                    """).update();
            fixture.migrate("db.changelog-master");
            assertThat(sql.sql("SELECT payload FROM outbox WHERE destination='model.jobs' AND published_at IS NULL")
                    .query(String.class).list()).containsExactly("pending");
            assertThat(sql.sql("SELECT payload FROM outbox WHERE destination='model.jobs' AND published_at IS NOT NULL")
                    .query(String.class).list()).containsExactly("latest");
            assertThat(sql.sql("SELECT count(*) FROM outbox WHERE destination='catalog.events'")
                    .query(Integer.class).single()).isEqualTo(2);
            assertThatThrownBy(() -> sql.sql("""
                    INSERT INTO outbox(id,destination,partition_key,payload,created_at)
                    VALUES (gen_random_uuid(),'model.jobs','pending','duplicate',now())
                    """).update()).isInstanceOf(DuplicateKeyException.class);
        }
    }

    @Test
    void alreadyIndexedCatalogKeepsOriginalLiquibaseHistory() throws Exception {
        try (var fixture = new ControlPostgresFixture(
                "001-region",
                "002-access",
                "003-publication",
                "026-evaluation-delivery"
        )) {
            var checksum = fixture.jdbcClient.sql("SELECT md5sum FROM databasechangelog WHERE id='026-evaluation-delivery'");
            String before = checksum.query(String.class).single();
            fixture.migrate("db.changelog-master");
            assertThat(checksum.query(String.class).single()).isEqualTo(before);
        }
    }
}
