package com.lifetrenz.darp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;

/**
 * Boots the real Spring context with real auto-configuration (no database on the classpath)
 * and checks the health endpoint over HTTP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthEndpointTest {

    private static final String HEALTH_PATH = "/actuator/health";
    private static final String STATUS_UP = "\"status\":\"UP\"";

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void healthIsUpWithoutDatabase() {
        ResponseEntity<String> response = restTemplate.getForEntity(HEALTH_PATH, String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains(STATUS_UP);
    }
}
