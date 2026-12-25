package dev.auctora;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class AuctoraApplication {
    public static void main(String[] args) {
        SpringApplication.run(AuctoraApplication.class, args);
    }
}
