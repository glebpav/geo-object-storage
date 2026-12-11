package io.geostore.control.adapter.persistence;

import io.geostore.control.application.boundary.RegionDirectory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class JdbcRegionDirectory implements RegionDirectory {
    private final JdbcClient jdbcClient;

    public JdbcRegionDirectory(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<Region> servingRegions() {
        return jdbcClient
                .sql("SELECT id,endpoint FROM region WHERE state='SERVING' ORDER BY id")
                .query(Region.class)
                .list();
    }
}
