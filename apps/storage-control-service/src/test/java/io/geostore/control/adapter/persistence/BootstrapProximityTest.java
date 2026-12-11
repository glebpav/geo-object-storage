package io.geostore.control.adapter.persistence;

import io.geostore.control.ControlPostgresFixture;
import io.geostore.control.application.boundary.RegionDirectory.Region;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "SCHEDULER_TEST_JDBC_URL", matches = ".+")
class BootstrapProximityTest {
    @Test
    void ranksServingRegionsByLatencyFromClosestAvailableOrigin() throws Exception {
        try (var database = new ControlPostgresFixture()) {
            database.jdbcClient.sql("""
                    INSERT INTO region VALUES ('A','https://a','SERVING',1),('B','https://b','SERVING',1),
                        ('C','https://c','SERVING',1),('D','https://d','RECOVERING',1)
                    """).update();
            var directory = new JdbcRegionDirectory(database.jdbcClient);
            var regions = directory.servingRegions(List.of(
                    "D",
                    "C"
            ));
            assertThat(regions).extracting(Region::id).containsExactly(
                    "C",
                    "B",
                    "A"
            );
        }
    }
}
