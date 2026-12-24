package io.github.victorpimentadev.playlists;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class AuthIT extends IntegrationTest {

    private static Map<String, String> credentials(String email, String password) {
        return Map.of("email", email, "password", password);
    }

    @Test
    void registerThenLoginThenMe() {
        String email = uniqueEmail();

        ResponseEntity<JsonNode> registered = post("/api/v1/auth/register", null, credentials(email, PASSWORD));
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(registered.getBody().get("email").asText()).isEqualTo(email);
        assertThat(UUID.fromString(registered.getBody().get("id").asText())).isNotNull();
        assertThat(Instant.parse(registered.getBody().get("createdAt").asText())).isBeforeOrEqualTo(Instant.now());
        assertThat(registered.getBody().has("password")).isFalse();
        assertThat(registered.getBody().has("passwordHash")).isFalse();

        ResponseEntity<JsonNode> login = post("/api/v1/auth/login", null, credentials(email, PASSWORD));
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login.getBody().get("tokenType").asText()).isEqualTo("Bearer");
        assertThat(login.getBody().get("expiresIn").asLong()).isEqualTo(3600);
        assertThat(login.getHeaders().getCacheControl()).contains("no-store");

        ResponseEntity<JsonNode> me = get("/api/v1/auth/me", login.getBody().get("accessToken").asText());
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody()).isEqualTo(registered.getBody());
    }

    @Test
    void storesOnlyABcryptHash() {
        String email = uniqueEmail();
        post("/api/v1/auth/register", null, credentials(email, PASSWORD));

        String hash = jdbc.queryForObject("select password_hash from users where email = ?", String.class, email);

        assertThat(hash).startsWith("$2a$").doesNotContain(PASSWORD);
    }

    @Test
    void emailIsCaseInsensitive() {
        String email = uniqueEmail();
        String shouted = email.toUpperCase();

        ResponseEntity<JsonNode> registered = post("/api/v1/auth/register", null, credentials(shouted, PASSWORD));
        assertThat(registered.getBody().get("email").asText()).isEqualTo(email);
        assertThat(post("/api/v1/auth/login", null, credentials(shouted, PASSWORD)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertProblem(post("/api/v1/auth/register", null, credentials(email, PASSWORD)),
                HttpStatus.CONFLICT, "email_taken");
    }

    @Test
    void onlyOneOfManyConcurrentRegistrationsWins() throws Exception {
        String email = uniqueEmail();
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            List<Future<ResponseEntity<JsonNode>>> calls = pool.invokeAll(Collections.nCopies(6,
                    () -> post("/api/v1/auth/register", null, credentials(email, PASSWORD))));
            int created = 0;
            for (Future<ResponseEntity<JsonNode>> call : calls) {
                ResponseEntity<JsonNode> response = call.get();
                if (response.getStatusCode() == HttpStatus.CREATED) {
                    created++;
                } else {
                    assertProblem(response, HttpStatus.CONFLICT, "email_taken");
                }
            }
            assertThat(created).isEqualTo(1);
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aDuplicateRegistrationKeepsPersonalDataOutOfTheAppAndDatabaseLogs(CapturedOutput logs) {
        String email = uniqueEmail();
        post("/api/v1/auth/register", null, credentials(email, PASSWORD));

        assertProblem(post("/api/v1/auth/register", null, credentials(email, PASSWORD)),
                HttpStatus.CONFLICT, "email_taken");
        assertProblem(post("/api/v1/auth/login", null, credentials(email, "wrong-password-here")),
                HttpStatus.UNAUTHORIZED, "invalid_credentials");

        assertThat(logs.getOut() + logs.getErr()).doesNotContain(email, PASSWORD, "wrong-password-here", "users_email_key");
        assertThat(POSTGRES.getLogs()).as("database server log").doesNotContain(email);
    }

    @Test
    void wrongPasswordAndUnknownEmailAreIndistinguishable() {
        String email = uniqueEmail();
        post("/api/v1/auth/register", null, credentials(email, PASSWORD));

        ResponseEntity<JsonNode> wrongPassword =
                post("/api/v1/auth/login", null, credentials(email, "not-the-right-password"));
        ResponseEntity<JsonNode> unknownEmail =
                post("/api/v1/auth/login", null, credentials(uniqueEmail(), PASSWORD));

        assertProblem(wrongPassword, HttpStatus.UNAUTHORIZED, "invalid_credentials");
        assertThat(unknownEmail.getStatusCode()).isEqualTo(wrongPassword.getStatusCode());
        assertThat(unknownEmail.getBody()).isEqualTo(wrongPassword.getBody());
    }

    @Test
    void aLoginPasswordShorterThanThePolicyIsJustWrong() {
        assertProblem(post("/api/v1/auth/login", null, credentials(uniqueEmail(), "short")),
                HttpStatus.UNAUTHORIZED, "invalid_credentials");
    }

    @Test
    void passwordsAreNotTruncatedToTheBcryptLimit() {
        String email = uniqueEmail();
        String exactly72Bytes = "a".repeat(72);
        assertThat(post("/api/v1/auth/register", null, credentials(email, exactly72Bytes)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        assertThat(post("/api/v1/auth/login", null, credentials(email, exactly72Bytes)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertProblem(post("/api/v1/auth/login", null, credentials(email, exactly72Bytes + "b")),
                HttpStatus.UNAUTHORIZED, "invalid_credentials");
    }

    @Test
    void registerValidatesEmailAndPassword() {
        assertValidationFailed(credentials("not-an-email", PASSWORD), "email");
        assertValidationFailed(credentials(uniqueEmail(), "eleven-char"), "password");
        assertValidationFailed(credentials(uniqueEmail(), "a".repeat(73)), "password");
        // 37 characters, 73 bytes: the limit is in bytes, not characters.
        assertValidationFailed(credentials(uniqueEmail(), "é".repeat(36) + "a"), "password");
        assertValidationFailed(credentials("a".repeat(250) + "@example.com", PASSWORD), "email");

        Map<String, String> nothing = new HashMap<>();
        ResponseEntity<JsonNode> response = post("/api/v1/auth/register", null, nothing);
        assertProblem(response, HttpStatus.BAD_REQUEST, "validation_failed");
        assertThat(response.getBody().findValuesAsText("field")).contains("email", "password");
    }

    private void assertValidationFailed(Map<String, String> body, String field) {
        ResponseEntity<JsonNode> response = post("/api/v1/auth/register", null, body);
        assertProblem(response, HttpStatus.BAD_REQUEST, "validation_failed");
        assertThat(response.getBody().get("detail").asText()).isEqualTo("Request validation failed");
        assertThat(response.getBody().get("errors").get(0).get("field").asText()).isEqualTo(field);
        assertThat(response.getBody().toString()).doesNotContain(PASSWORD);
    }

    @Test
    void loginRequiresBothFields() {
        assertProblem(post("/api/v1/auth/login", null, Map.of("email", uniqueEmail())),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post("/api/v1/auth/login", null, Map.of("password", PASSWORD)),
                HttpStatus.BAD_REQUEST, "validation_failed");
    }

    @Test
    void aStaleTokenDoesNotBlockPublicPaths() {
        String email = uniqueEmail();
        post("/api/v1/auth/register", null, credentials(email, PASSWORD));

        assertThat(post("/api/v1/auth/login", "stale-or-garbage-token", credentials(email, PASSWORD)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get("/actuator/health", "stale-or-garbage-token").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void malformedJsonIsABadRequest() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        assertProblem(http.exchange("/api/v1/auth/login", HttpMethod.POST, new HttpEntity<>("{not json", headers),
                JsonNode.class), HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void wrongMediaTypeAndMethodHaveTheirOwnCodes() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);
        assertProblem(http.exchange("/api/v1/auth/login", HttpMethod.POST, new HttpEntity<>("hello", headers),
                JsonNode.class), HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type");

        assertProblem(delete("/api/v1/auth/me", newUserToken()), HttpStatus.METHOD_NOT_ALLOWED, "method_not_allowed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad\\u0000text", "bad\\ud800text"})
    void textPostgresCannotStoreIsABadRequest(String jsonEscapedText) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"email\":\"" + jsonEscapedText + "@example.com\",\"password\":\"" + PASSWORD + "\"}";

        for (String path : List.of("/api/v1/auth/register", "/api/v1/auth/login")) {
            assertProblem(http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class),
                    HttpStatus.BAD_REQUEST, "bad_request");
        }
    }

    @Test
    void ignoresUnknownAndServerControlledProperties() {
        String email = uniqueEmail();
        UUID chosen = UUID.randomUUID();
        Map<String, Object> body = Map.of("email", email, "password", PASSWORD, "id", chosen, "admin", true);

        ResponseEntity<JsonNode> registered = post("/api/v1/auth/register", null, body);

        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(registered.getBody().get("id").asText()).isNotEqualTo(chosen.toString());
    }

    @Test
    void aTokenForAUserThatNoLongerExistsIsUnauthorizedOnMe() {
        String token = newUserToken();
        String id = get("/api/v1/auth/me", token).getBody().get("id").asText();
        jdbc.update("delete from users where id = ?::uuid", id);

        ResponseEntity<JsonNode> response = get("/api/v1/auth/me", token);

        assertProblem(response, HttpStatus.UNAUTHORIZED, "unauthorized");
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Bearer");
    }
}
