package io.geostore.control;

import liquibase.integration.spring.SpringLiquibase;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

public final class ControlPostgresFixture implements AutoCloseable {
    public final JdbcClient jdbcClient;
    public final TransactionTemplate transactionTemplate;
    private final JdbcClient admin;
    private final DriverManagerDataSource database;
    private final String schema = "control_test_" + UUID.randomUUID().toString().replace(
            "-",
            ""
    );

    public ControlPostgresFixture() throws Exception {
        this("db.changelog-master");
    }

    public ControlPostgresFixture(String... changes) throws Exception {
        String url = System.getenv("SCHEDULER_TEST_JDBC_URL");
        String password = System.getenv("SCHEDULER_TEST_DB_PASSWORD");
        admin = JdbcClient.create(new DriverManagerDataSource(
                url,
                "postgres",
                password
        ));
        admin.sql("CREATE SCHEMA " + schema).update();
        database = new DriverManagerDataSource(
                url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                "postgres",
                password
        );
        jdbcClient = JdbcClient.create(database);
        transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(database));
        try {
            for (String change : changes) migrate(change);
        } catch (Exception failure) {
            close();
            throw failure;
        }
    }

    public void migrate(String change) throws Exception {
        var migration = new SpringLiquibase();
        migration.setDataSource(database);
        migration.setChangeLog("classpath:/db/changelog/" + change + ".yaml");
        migration.afterPropertiesSet();
    }

    @Override
    public void close() {
        admin.sql("DROP SCHEMA " + schema + " CASCADE").update();
    }
}
