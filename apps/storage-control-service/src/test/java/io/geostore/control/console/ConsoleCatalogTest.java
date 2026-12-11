package io.geostore.control.console;

import static org.assertj.core.api.Assertions.*;

import io.geostore.control.adapter.console.JdbcPlacementConsole;
import io.geostore.control.adapter.consoleadmin.JdbcConsoleConfiguration;
import io.geostore.control.adapter.consoleadmin.JdbcOperationalHistory;
import io.geostore.control.adapter.identityadmin.JdbcEnrollmentCatalog;
import io.geostore.control.adapter.scheduling.EvaluationSignals;
import io.geostore.control.application.boundary.console.PlacementConsole;
import io.geostore.control.application.boundary.consoleadmin.ConsoleConfiguration;
import io.geostore.control.application.boundary.consoleadmin.OperationalHistory;
import io.geostore.control.application.boundary.identityadmin.EnrollmentCatalog;

import liquibase.integration.spring.SpringLiquibase;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.*;

import javax.sql.DataSource;

@Testcontainers
@SpringJUnitConfig(ConsoleCatalogTest.Config.class)
class ConsoleCatalogTest {
    @Container
    static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:17-alpine");

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    @Import({
        JdbcConsoleConfiguration.class,
        JdbcOperationalHistory.class,
        JdbcPlacementConsole.class,
        EvaluationSignals.class,
        JdbcEnrollmentCatalog.class
    })
    static class Config {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(
                DATABASE.getJdbcUrl(),
                DATABASE.getUsername(),
                DATABASE.getPassword()
            );
        }

        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        JdbcClient jdbcClient(DataSource dataSource) {
            return JdbcClient.create(dataSource);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        SpringLiquibase liquibase(DataSource dataSource) {
            var liquibase = new SpringLiquibase();
            liquibase.setDataSource(dataSource);
            liquibase.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
            return liquibase;
        }
    }

    @Autowired JdbcClient jdbcClient;
    @Autowired ConsoleConfiguration consoleConfiguration;
    @Autowired OperationalHistory operationalHistory;
    @Autowired PlacementConsole placementConsole;
    @Autowired EnrollmentCatalog enrollmentCatalog;

    @Test
    void assignmentChecksRevisionAndPermissionThenMakesARecoverableObligation() {
        UUID admin = UUID.randomUUID(),
                viewer = UUID.randomUUID(),
                bucket = UUID.randomUUID(),
                revision = UUID.randomUUID();
        jdbcClient.sql("INSERT INTO system_grant VALUES (?,'MANAGE_POLICY')").param(admin).update();
        jdbcClient
                .sql(
                        "INSERT INTO region VALUES ('A','https://a.example','SERVING',1) ON"
                            + " CONFLICT DO NOTHING")
                .update();
        jdbcClient
                .sql(
                        "INSERT INTO region VALUES ('B','https://b.example','SERVING',1) ON"
                            + " CONFLICT DO NOTHING")
                .update();
        jdbcClient
                .sql(
                        "INSERT INTO bucket(id,name,created_by,request_id,created_at,acl_revision)"
                            + " VALUES (?,?,?,?,now(),1)")
                .params(
                    bucket,
                    "test-" + bucket,
                    admin,
                    UUID.randomUUID()
                )
                .update();
        jdbcClient
                .sql("INSERT INTO bucket_grant VALUES (?,?,'BUCKET_ADMIN'),(?,?,'PLAN_VIEWER')")
                .params(
                    bucket,
                    admin,
                    bucket,
                    viewer
                )
                .update();
        UUID original = UUID.fromString("10000000-0000-4000-8000-000000000001");
        jdbcClient
                .sql(
                        "INSERT INTO"
                            + " object_head(bucket_id,object_key,catalog_revision,storage_class_id)"
                            + " VALUES (?,'document',1,?)")
                .params(
                    bucket,
                    original
                )
                .update();
        jdbcClient
                .sql(
                        "INSERT INTO object_revision VALUES"
                            + " (?,?,'document',5,'text/plain','digest',now())")
                .params(
                    revision,
                    bucket
                )
                .update();
        jdbcClient
                .sql("UPDATE object_head SET current_revision_id=? WHERE bucket_id=?")
                .params(
                    revision,
                    bucket
                )
                .update();
        var newClass =
                consoleConfiguration.saveClass(
                    admin,
                    new ConsoleConfiguration.ClassEdit(
                        null,
                        null,
                        "Archive-" + bucket,
                        2,
                        2,
                        List.of(
                            "A",
                            "B"
                        ),
                        Map.of(
                            "B",
                            3.0
                        )
                    )
                );
        assertThat(newClass.demandProfile()).containsEntry(
            "B",
            3.0
        );
        assertThat(placementConsole.read(
            viewer,
            bucket,
            "document"
        ).canAssign()).isFalse();
        assertThatThrownBy(
                        () ->
                                placementConsole.assign(
                                    viewer,
                                    bucket,
                                    "document",
                                    revision,
                                    newClass.id()
                                ))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(
                        () ->
                                placementConsole.assign(
                                    admin,
                                    bucket,
                                    "document",
                                    UUID.randomUUID(),
                                    newClass.id()
                                ))
                .isInstanceOf(PlacementConsole.Conflict.class);
        placementConsole.assign(
            admin,
            bucket,
            "document",
            revision,
            newClass.id()
        );
        placementConsole.assign(
            admin,
            bucket,
            "document",
            revision,
            newClass.id()
        );
        var placement = placementConsole.read(
            admin,
            bucket,
            "document"
        );
        assertThat(placement.minReplicas()).isEqualTo(2);
        assertThat(placement.classId()).isEqualTo(newClass.id());
        assertThat(
                        jdbcClient
                                .sql("SELECT count(*) FROM evaluation_signal WHERE revision_id=?")
                                .param(revision)
                                .query(Integer.class)
                                .single())
                .isEqualTo(1);
        assertThatThrownBy(
                        () ->
                                consoleConfiguration.archiveClass(
                                    admin,
                                    newClass.id(),
                                    newClass.version()
                                ))
                .isInstanceOf(ConsoleConfiguration.Conflict.class);
        assertThatThrownBy(() -> operationalHistory.grants(
            viewer,
            bucket
        ))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(operationalHistory.grants(
            admin,
            bucket
        )).hasSize(2);
        assertThat(operationalHistory.search(
            viewer,
            bucket,
            null,
            null
        )).isEmpty();
        UUID operation = UUID.randomUUID(), internal = UUID.randomUUID();
        jdbcClient
                .sql(
                        "INSERT INTO"
                            + " catalog_operation(id,client_operation_id,owner_id,bucket_id,object_key,kind,status,content_fingerprint,created_at)"
                            + " VALUES (?,?,?,?,'document','DELETE','PENDING','-',now())")
                .params(
                    internal,
                    operation,
                    admin,
                    bucket
                )
                .update();
        jdbcClient.sql("INSERT INTO operation_barrier VALUES (?,2)").param(internal).update();
        jdbcClient
                .sql("INSERT INTO barrier_region VALUES (?,'A',now()),(?,'B',NULL)")
                .params(
                    internal,
                    internal
                )
                .update();
        assertThat(placementConsole.operation(
            viewer,
            operation
        ).awaitingRegions())
                .containsExactly("B");
        assertThat(operationalHistory.search(
            viewer,
            bucket,
            "document",
            "B"
        ))
                .extracting(OperationalHistory.Entry::id)
                .containsExactly(operation);
        assertThatThrownBy(() -> placementConsole.operation(
            UUID.randomUUID(),
            operation
        ))
                .isInstanceOf(PlacementConsole.Missing.class);
    }

    @Test
    void newlyEnrolledRegionStaysJoiningAndCannotBecomeFallback() {
        UUID admin = UUID.randomUUID(),
                registration = UUID.randomUUID(),
                subject = UUID.randomUUID(),
                client = UUID.randomUUID();
        jdbcClient
                .sql("INSERT INTO system_grant VALUES (?,'MANAGE_REGIONS')")
                .param(admin)
                .update();
        jdbcClient.sql("INSERT INTO region VALUES ('A','https://a.example','SERVING',1) ON CONFLICT DO NOTHING")
                .update();
        var estimate = new EnrollmentCatalog.NetworkEstimate(
            40d,
            0.015
        );
        var request =
                new EnrollmentCatalog.Request(
                    registration,
                    "D",
                    URI.create("https://d.example"),
                    "worker1",
                    new EnrollmentCatalog.Capacity(
                        10000,
                        0.5,
                        0.98,
                        1
                    ),
                    List.of(new EnrollmentCatalog.PeerLink(
                        "A",
                        estimate,
                        estimate
                    ))
                );
        enrollmentCatalog.begin(request);
        enrollmentCatalog.begin(request);
        enrollmentCatalog.bind(
            registration,
            subject,
            client
        );
        enrollmentCatalog.bind(
            registration,
            subject,
            client
        );
        assertThat(enrollmentCatalog.hasInstance(
            "D",
            client
        )).isTrue();
        assertThat(enrollmentCatalog.hasInstance(
            "B",
            client
        )).isFalse();
        assertThat(enrollmentCatalog.regions())
                .anyMatch(
                        r ->
                                r.regionId().equals("D")
                                        && r.state().equals("JOINING")
                                        && r.instances().size() == 1);
        var active = consoleConfiguration.routing(admin);
        assertThatThrownBy(
                        () ->
                                consoleConfiguration.saveRouting(
                                    admin,
                                    new ConsoleConfiguration.Routing(
                                        active.version(),
                                        "D",
                                        1000,
                                        1000,
                                        256,
                                        1024,
                                        5000
                                    )
                                ))
                .isInstanceOf(IllegalArgumentException.class);
        jdbcClient
                .sql(
                        "INSERT INTO region VALUES ('A','https://a.example','SERVING',1) ON"
                            + " CONFLICT DO NOTHING")
                .update();
        var saved =
                consoleConfiguration.saveRouting(
                    admin,
                    new ConsoleConfiguration.Routing(
                        active.version(),
                        "A",
                        30000,
                        5000,
                        16384,
                        65536,
                        60000
                    )
                );
        assertThat(saved.version()).isEqualTo(active.version() + 1);
        assertThat(saved.probeBudgetBytes()).isEqualTo(65536);
        assertThatThrownBy(() -> consoleConfiguration.saveRouting(
            admin,
            active
        ))
                .isInstanceOf(ConsoleConfiguration.Conflict.class);
    }
}
