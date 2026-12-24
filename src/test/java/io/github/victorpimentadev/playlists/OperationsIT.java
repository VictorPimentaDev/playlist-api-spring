package io.github.victorpimentadev.playlists;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class OperationsIT extends IntegrationTest {

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health/liveness", "/actuator/health/readiness"})
    void probesArePublicAndRevealOnlyTheStatus(String path) {
        ResponseEntity<JsonNode> response = get(path, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().fieldNames()).toIterable().containsExactly("status");
        assertThat(response.getBody().get("status").asText()).isEqualTo("UP");
    }

    @Test
    void overallHealthIsPublicAndRevealsNoComponents() {
        ResponseEntity<JsonNode> response = get("/actuator/health", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().fieldNames()).toIterable().containsExactlyInAnyOrder("status", "groups");
        assertThat(response.getBody().get("status").asText()).isEqualTo("UP");
    }

    @Test
    void flywayOwnsTheSchema() {
        Integer applied = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where success and version = '1'", Integer.class);

        assertThat(applied).isEqualTo(1);
    }
}
