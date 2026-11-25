package com.pulsehub.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point for the PulseHub control-plane service.
 */
@SpringBootApplication
public class PulseHubApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(PulseHubApiApplication.class, args);
    }
}
