package io.geostore.region;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class RegionalStorageApplication {
    public static void main(String[] args) {
        SpringApplication.run(
                RegionalStorageApplication.class,
                args
        );
    }
}
