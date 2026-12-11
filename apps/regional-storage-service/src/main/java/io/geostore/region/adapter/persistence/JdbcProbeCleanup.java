package io.geostore.region.adapter.persistence;

import io.geostore.region.application.boundary.ProbeCleanup;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcProbeCleanup implements ProbeCleanup {
    private final JdbcClient jdbcClient;

    public JdbcProbeCleanup(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }
    public void reserve(String key) {
        jdbcClient.sql("INSERT INTO probe_cleanup(physical_key) VALUES (?)").param(key).update();
    }
    public void finish(String key) {
        jdbcClient.sql("DELETE FROM probe_cleanup WHERE physical_key=?").param(key).update();
    }
    public List<String> overdue() {
        return jdbcClient.sql("SELECT physical_key FROM probe_cleanup WHERE sweep_after < now() LIMIT 64")
                .query(String.class).list();
    }
}
