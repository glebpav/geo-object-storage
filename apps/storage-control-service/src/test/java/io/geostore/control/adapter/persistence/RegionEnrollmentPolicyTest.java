package io.geostore.control.adapter.persistence;

import com.diploma.storagepolicy.application.usecase.revision.CalculateRevisionPolicyUseCase;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyInput;
import com.diploma.storagepolicy.domain.revision.RevisionPolicyResult;
import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.application.boundary.PolicyDemandSource;
import io.geostore.control.adapter.identityadmin.JdbcEnrollmentCatalog;
import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;
import io.geostore.control.application.usecase.identityadmin.RegisterRegionUseCase;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class RegionEnrollmentPolicyTest {
    @Test
    void addingMeasuredLinksRepairsLegacyRegionAndEnablesTwoRequiredCopies() throws Exception {
        try (var fixture = new ControlPostgresFixture()) {
            var sql = fixture.jdbcClient;
            var admin = UUID.randomUUID();
            sql.sql("INSERT INTO system_grant VALUES (?,'MANAGE_REGIONS')").param(admin).update();
            sql.sql("INSERT INTO region VALUES ('A','https://a.example','SERVING',1)").update();
            var catalog = new JdbcEnrollmentCatalog(sql);
            var register = new RegisterRegionUseCase(
                    catalog,
                    region -> {}
            );
            var link = new EnrollmentCatalog.PeerLink(
                    "A",
                    new EnrollmentCatalog.NetworkEstimate(
                            45d,
                            0.018
                    ),
                    new EnrollmentCatalog.NetworkEstimate(
                            40d,
                            0.015
                    )
            );
            assertThatThrownBy(() -> fixture.transactionTemplate.executeWithoutResult(
                    status -> register.execute(
                            admin,
                            request(List.of())
                    )
            )).isInstanceOf(IllegalArgumentException.class);
            assertThat(catalog.regions()).extracting(EnrollmentCatalog.Region::regionId).containsExactly("A");
            fixture.transactionTemplate.executeWithoutResult(status -> register.execute(
                    admin,
                    request(List.of(link))
            ));
            assertThat(catalog.regions()).filteredOn(region -> region.regionId().equals("D")).singleElement()
                    .satisfies(region -> {
                        assertThat(region.connectedPeers()).containsExactly("A");
                        assertThat(region.state()).isEqualTo("JOINING");
                    });
            // Simulate data written before link enrollment existed.
            sql.sql("DELETE FROM model_link WHERE source='D' OR destination='D'").update();
            sql.sql("UPDATE region SET state='SERVING' WHERE id='D'").update();
            var classId = UUID.fromString("10000000-0000-4000-8000-000000000001");
            var revision = UUID.randomUUID();
            var bucket = UUID.randomUUID();
            sql.sql("INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision) VALUES (?,'fixture',?,?,now(),1)")
                    .params(
                            bucket,
                            admin,
                            UUID.randomUUID()
                    ).update();
            sql.sql("INSERT INTO object_head VALUES (?,'key',null,1,?)").params(
                    bucket,
                    classId
            ).update();
            sql.sql("INSERT INTO object_revision VALUES (?,?,'key',10,'text/plain','checksum',now())").params(
                    revision,
                    bucket
            ).update();
            sql.sql("INSERT INTO object_representation VALUES (?,?,'A','key','NONE',10,'checksum','READY')").params(
                    UUID.randomUUID(),
                    revision
            ).update();
            var inputs = new PolicyInputs(
                    sql,
                    new DefaultListableBeanFactory().getBeanProvider(PolicyDemandSource.class)
            );
            var context = new PolicyInputs.Context(
                    revision,
                    classId,
                    1,
                    1,
                    1,
                    10,
                    2,
                    2,
                    "A,D"
            );
            assertThat(calculate(
                    inputs,
                    context
            ).remainingDeficit()).isEqualTo(1);
            for (int attempt = 0; attempt < 2; attempt++) {
                fixture.transactionTemplate.executeWithoutResult(status -> register.execute(
                        admin,
                        request(List.of(link))
                ));
            }
            var result = calculate(
                    inputs,
                    context
            );
            assertThat(result.remainingDeficit()).isZero();
            assertThat(result.targets()).extracting(RevisionPolicyResult.Target::region).containsExactly(
                    "A",
                    "D"
            );
            assertThat(sql.sql("SELECT latency_ms FROM model_link WHERE source='A' AND destination='D'")
                    .query(Double.class).single()).isEqualTo(40d);
            assertThat(sql.sql("SELECT transfer_price FROM model_link WHERE source='D' AND destination='A'")
                    .query(Double.class).single()).isEqualTo(0.018);
        }
    }

    private RevisionPolicyResult calculate(
            PolicyInputs inputs,
            PolicyInputs.Context context
    ) {
        var input = new ObjectMapper().convertValue(
                inputs.load(
                    UUID.randomUUID(),
                    context
                ),
                RevisionPolicyInput.class
        );
        return new CalculateRevisionPolicyUseCase().execute(input);
    }

    private EnrollmentCatalog.Request request(List<EnrollmentCatalog.PeerLink> links) {
        return new EnrollmentCatalog.Request(
                null,
                "D",
                URI.create("https://d.example"),
                null,
                new EnrollmentCatalog.Capacity(
                        1_000_000_000L,
                        0.02,
                        0.99,
                        1
                ),
                links
        );
    }
}
