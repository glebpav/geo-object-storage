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

    public List<Region> servingRegions(List<String> preferredRegions) {
        return jdbcClient
                .sql("""
                        WITH available AS (
                            SELECT id,endpoint FROM region WHERE state='SERVING'
                        ), origin AS (
                            SELECT id FROM available
                            ORDER BY array_position(CAST(:preferred AS text[]),id) NULLS LAST,id LIMIT 1
                        )
                        SELECT r.id,r.endpoint FROM available r CROSS JOIN origin
                        LEFT JOIN model_link l ON l.source=origin.id AND l.destination=r.id
                        ORDER BY (r.id=origin.id) DESC,l.latency_ms NULLS LAST,r.id
                        """)
                .param(
                        "preferred",
                        preferredRegions.toArray(String[]::new)
                )
                .query(Region.class)
                .list();
    }
}
