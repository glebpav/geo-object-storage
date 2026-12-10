package io.geostore.policy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class StoragePolicyApplication {
    public static void main(String[] args) {
        SpringApplication.run(
                StoragePolicyApplication.class,
                args
        );
    }
}
