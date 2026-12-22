package com.pcwatch.backend;

import com.pcwatch.backend.config.PcWatchProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(PcWatchProperties.class)
public class PcWatchBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(PcWatchBackendApplication.class, args);
    }
}
