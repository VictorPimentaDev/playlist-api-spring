package io.github.victorpimentadev.playlists;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class OpenApiIT extends IntegrationTest {

    private JsonNode api;

    @BeforeEach
    void readDocument() {
        ResponseEntity<JsonNode> response = get("/v3/api-docs", null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        api = response.getBody();
    }

    private JsonNode operation(String method, String path) {
        return api.get("paths").get(path).get(method);
    }

    @ParameterizedTest
    @CsvSource({
        "post,   /api/v1/auth/register,                  201",
        "post,   /api/v1/auth/login,                     200",
        "get,    /api/v1/auth/me,                        200",
        "post,   /api/v1/tracks,                         201",
        "get,    /api/v1/tracks,                         200",
        "get,    /api/v1/tracks/{id},                    200",
        "put,    /api/v1/tracks/{id},                    200",
        "delete, /api/v1/tracks/{id},                    204",
        "post,   /api/v1/playlists,                      201",
        "get,    /api/v1/playlists,                      200",
        "get,    /api/v1/playlists/{id},                 200",
        "put,    /api/v1/playlists/{id},                 200",
        "delete, /api/v1/playlists/{id},                 204",
        "get,    /api/v1/playlists/{id}/tracks,          200",
        "put,    /api/v1/playlists/{id}/tracks/{trackId},    204",
        "delete, /api/v1/playlists/{id}/tracks/{trackId},    204",
    })
    void documentsEveryOperationWithItsSuccessAndProblemResponses(String method, String path, String success) {
        JsonNode responses = operation(method, path).get("responses");

        assertThat(responses.has(success)).as("success status").isTrue();
        assertThat(responses.get("default").get("content").get("application/problem+json")
                .get("schema").get("$ref").asText()).isEqualTo("#/components/schemas/Problem");
        assertThat(operation(method, path).path("parameters").findValuesAsText("name")).doesNotContain("userId");
    }

    @Test
    void declaresBearerAuthGloballyExceptForPublicOperations() {
        JsonNode scheme = api.get("components").get("securitySchemes").get("bearerAuth");
        assertThat(scheme.get("type").asText()).isEqualTo("http");
        assertThat(scheme.get("scheme").asText()).isEqualTo("bearer");
        assertThat(scheme.get("bearerFormat").asText()).isEqualTo("JWT");
        assertThat(api.get("security").get(0).has("bearerAuth")).isTrue();

        assertThat(operation("post", "/api/v1/auth/register").get("security")).isEmpty();
        assertThat(operation("post", "/api/v1/auth/login").get("security")).isEmpty();
        assertThat(operation("get", "/api/v1/auth/me").has("security")).isFalse();
    }

    @Test
    void problemSchemaMatchesTheErrorBody() {
        JsonNode properties = api.get("components").get("schemas").get("Problem").get("properties");

        assertThat(properties.fieldNames()).toIterable()
                .contains("type", "title", "status", "detail", "instance", "code", "errors");
    }

    @Test
    void schemasCarryTheValidationRules() {
        JsonNode schemas = api.get("components").get("schemas");

        assertThat(schemas.get("TrackRequest").get("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("title", "artist");
        assertThat(schemas.get("TrackUpdateRequest").get("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("title", "artist", "version");
        assertThat(schemas.get("TrackRequest").get("properties").get("title").get("maxLength").asInt()).isEqualTo(200);
        assertThat(schemas.get("TrackRequest").get("properties").get("durationSeconds").get("maximum").asInt())
                .isEqualTo(86400);
        assertThat(schemas.get("PagedModelTrackResponse").get("properties").fieldNames()).toIterable()
                .containsExactlyInAnyOrder("content", "page");
    }

    @Test
    void listsDocumentPaging() {
        assertThat(operation("get", "/api/v1/tracks").get("parameters").findValuesAsText("name"))
                .contains("page", "size", "sort");
    }

    @Test
    void hidesTheErrorEndpoint() {
        assertThat(api.get("paths").has("/error")).isFalse();
    }

    @Test
    void swaggerUiIsPublic() {
        ResponseEntity<String> ui =
                http.exchange("/swagger-ui/index.html", HttpMethod.GET, null, String.class);

        assertThat(ui.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ui.getBody()).contains("swagger-ui");
        assertThat(http.exchange("/swagger-ui.html", HttpMethod.GET, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }
}
