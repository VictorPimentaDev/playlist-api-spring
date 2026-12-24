package io.github.victorpimentadev.playlists;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.function.Consumer;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityIT extends IntegrationTest {

    private static final Consumer<JwtClaimsSet.Builder> NO_CHANGE = claims -> { };

    @ParameterizedTest
    @ValueSource(strings = {
        "/api/v1/tracks", "/api/v1/playlists", "/api/v1/auth/me", "/api/v1/nope",
        "/actuator", "/actuator/env", "/actuator/metrics", "/error"
    })
    void everyOtherPathNeedsAToken(String path) {
        ResponseEntity<JsonNode> response = get(path, null);

        assertProblem(response, HttpStatus.UNAUTHORIZED, "unauthorized");
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
        assertThat(response.getBody().get("instance").asText()).isEqualTo(path);
    }

    @Test
    void aValidTokenPassesAndUnknownRoutesAreNotFound() {
        assertProblem(get("/api/v1/nope", forged(JWT_SECRET, MacAlgorithm.HS256, NO_CHANGE)),
                HttpStatus.NOT_FOUND, "not_found");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/env", "/actuator/metrics"})
    void actuatorExposesOnlyHealthEvenWithAToken(String path) {
        assertProblem(get(path, forged(JWT_SECRET, MacAlgorithm.HS256, NO_CHANGE)),
                HttpStatus.NOT_FOUND, "not_found");
    }

    @Test
    void rejectsGarbage() {
        assertUnauthorized("not-a-jwt");
    }

    @Test
    void rejectsATokenSignedWithAnotherKey() {
        assertUnauthorized(forged("another-secret-another-secret-another-secret", MacAlgorithm.HS256, NO_CHANGE));
    }

    @Test
    void rejectsATamperedPayload() {
        String[] parts = forged(JWT_SECRET, MacAlgorithm.HS256, NO_CHANGE).split("\\.");
        parts[1] = encode("{\"iss\":\"playlist-api\",\"sub\":\"" + UUID.randomUUID() + "\"}");
        assertUnauthorized(String.join(".", parts));
    }

    @Test
    void rejectsAnExpiredToken() {
        Instant longAgo = Instant.now().minusSeconds(3600);
        assertUnauthorized(forged(JWT_SECRET, MacAlgorithm.HS256,
                claims -> claims.issuedAt(longAgo.minusSeconds(60)).expiresAt(longAgo)));
    }

    @Test
    void rejectsAWrongIssuer() {
        assertUnauthorized(forged(JWT_SECRET, MacAlgorithm.HS256, claims -> claims.issuer("someone-else")));
    }

    @Test
    void rejectsAMissingIssuer() {
        assertUnauthorized(forged(JWT_SECRET, MacAlgorithm.HS256, claims -> claims.claims(c -> c.remove("iss"))));
    }

    @Test
    void pinsTheAlgorithm() {
        // The right key under the wrong algorithm. The test secret is 64 bytes, enough for HS512.
        assertUnauthorized(forged(JWT_SECRET, MacAlgorithm.HS512, NO_CHANGE));
    }

    @Test
    void rejectsAnUnsignedToken() {
        String header = encode("{\"alg\":\"none\"}");
        String payload = encode("{\"iss\":\"playlist-api\",\"sub\":\"" + UUID.randomUUID() + "\","
                + "\"exp\":" + Instant.now().plusSeconds(600).getEpochSecond() + "}");
        assertUnauthorized(header + "." + payload + ".");
    }

    @Test
    void unexpectedFailuresRevealNothing() {
        ResponseEntity<JsonNode> response =
                get("/test/fault", forged(JWT_SECRET, MacAlgorithm.HS256, NO_CHANGE));

        assertProblem(response, HttpStatus.INTERNAL_SERVER_ERROR, "internal_server_error");
        assertThat(response.getBody().toString()).doesNotContain(FaultController.INTERNAL_DETAIL, "Exception", "trace");
    }

    @Test
    void requestsTheFirewallRefusesStillGetAProblem() {
        ResponseEntity<JsonNode> response = http.getRestTemplate().exchange(
                URI.create(http.getRootUri() + "/api/v1/tracks;jsessionid=1"), HttpMethod.GET,
                HttpEntity.EMPTY, JsonNode.class);

        assertProblem(response, HttpStatus.BAD_REQUEST, "bad_request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "text/html", "application/xml"})
    void errorsAreProblemJsonWhateverAcceptSays(String accept) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(MediaType.parseMediaTypes(accept));
        headers.setBearerAuth(forged(JWT_SECRET, MacAlgorithm.HS256, NO_CHANGE));

        assertProblem(http.exchange("/api/v1/nope", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class),
                HttpStatus.NOT_FOUND, "not_found");
        assertProblem(http.exchange("/api/v1/tracks/not-a-uuid", HttpMethod.GET, new HttpEntity<>(headers),
                JsonNode.class), HttpStatus.BAD_REQUEST, "bad_request");
        assertProblem(http.exchange("/test/fault", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class),
                HttpStatus.INTERNAL_SERVER_ERROR, "internal_server_error");

        headers.setBearerAuth("not-a-jwt");
        assertProblem(http.exchange("/api/v1/nope", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class),
                HttpStatus.UNAUTHORIZED, "unauthorized");

        assertProblem(http.exchange(URI.create(http.getRootUri() + "/api/v1/tracks;jsessionid=1"), HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class), HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void springSecurityDefaultHeadersStayOn() {
        HttpHeaders headers = get("/actuator/health", null).getHeaders();

        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(headers.getCacheControl()).contains("no-store");
    }

    private void assertUnauthorized(String token) {
        assertProblem(get("/api/v1/tracks", token), HttpStatus.UNAUTHORIZED, "unauthorized");
    }

    private static String forged(String secret, MacAlgorithm algorithm, Consumer<JwtClaimsSet.Builder> change) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer("playlist-api")
                .subject(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600));
        change.accept(claims);
        SecretKeySpec key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm.getName());
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(algorithm).build(), claims.build()))
                .getTokenValue();
    }

    private static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
