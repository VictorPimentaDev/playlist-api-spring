package io.github.victorpimentadev.playlists;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class TrackIT extends IntegrationTest {

    private static final String TRACKS = "/api/v1/tracks";

    private static Map<String, Object> fullTrack() {
        Map<String, Object> track = new HashMap<>();
        track.put("title", "Blue in Green");
        track.put("artist", "Miles Davis");
        track.put("album", "Kind of Blue");
        track.put("durationSeconds", 337);
        track.put("genre", "Jazz");
        return track;
    }

    private static Map<String, Object> with(Map<String, Object> track, String field, Object value) {
        Map<String, Object> copy = new HashMap<>(track);
        copy.put(field, value);
        return copy;
    }

    private static List<String> titles(ResponseEntity<JsonNode> page) {
        return page.getBody().get("content").findValuesAsText("title");
    }

    @Test
    void createThenRead() {
        String token = newUserToken();

        ResponseEntity<JsonNode> created = post(TRACKS, token, fullTrack());

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode track = created.getBody();
        assertThat(created.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo(TRACKS + "/" + track.get("id").asText());
        assertThat(track.get("title").asText()).isEqualTo("Blue in Green");
        assertThat(track.get("artist").asText()).isEqualTo("Miles Davis");
        assertThat(track.get("album").asText()).isEqualTo("Kind of Blue");
        assertThat(track.get("durationSeconds").asInt()).isEqualTo(337);
        assertThat(track.get("genre").asText()).isEqualTo("Jazz");
        assertThat(track.get("version").asLong()).isZero();
        assertThat(Instant.parse(track.get("updatedAt").asText()))
                .isAfterOrEqualTo(Instant.parse(track.get("createdAt").asText()));
        assertThat(track.has("ownerId")).isFalse();

        ResponseEntity<JsonNode> read = get(created.getHeaders().getFirst(HttpHeaders.LOCATION), token);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(read.getBody()).isEqualTo(track);
    }

    @Test
    void optionalFieldsMayBeOmitted() {
        JsonNode track = newTrack(newUserToken(), "Only Required");

        assertThat(track.get("album").isNull()).isTrue();
        assertThat(track.get("durationSeconds").isNull()).isTrue();
        assertThat(track.get("genre").isNull()).isTrue();
    }

    @Test
    void ignoresServerControlledProperties() {
        UUID chosen = UUID.randomUUID();
        Map<String, Object> body = fullTrack();
        body.put("id", chosen);
        body.put("version", 42);
        body.put("createdAt", "2000-01-01T00:00:00Z");
        body.put("ownerId", UUID.randomUUID());

        JsonNode track = post(TRACKS, newUserToken(), body).getBody();

        assertThat(track.get("id").asText()).isNotEqualTo(chosen.toString());
        assertThat(track.get("version").asLong()).isZero();
        assertThat(Instant.parse(track.get("createdAt").asText())).isAfter(Instant.parse("2020-01-01T00:00:00Z"));
    }

    @ParameterizedTest
    @CsvSource({"title,200", "artist,150", "album,150", "genre,50"})
    void acceptsTextUpToTheLimitAndRefusesOneMore(String field, int limit) {
        String token = newUserToken();

        assertThat(post(TRACKS, token, with(fullTrack(), field, "x".repeat(limit))).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);

        ResponseEntity<JsonNode> tooLong = post(TRACKS, token, with(fullTrack(), field, "x".repeat(limit + 1)));
        assertProblem(tooLong, HttpStatus.BAD_REQUEST, "validation_failed");
        assertThat(tooLong.getBody().get("errors").get(0).get("field").asText()).isEqualTo(field);
    }

    @ParameterizedTest
    @ValueSource(strings = {"title", "artist"})
    void requiredTextCannotBeMissingOrBlank(String field) {
        String token = newUserToken();

        assertProblem(post(TRACKS, token, with(fullTrack(), field, null)),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post(TRACKS, token, with(fullTrack(), field, "   ")),
                HttpStatus.BAD_REQUEST, "validation_failed");
    }

    @Test
    void durationHasARange() {
        String token = newUserToken();

        assertThat(post(TRACKS, token, with(fullTrack(), "durationSeconds", 1)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(post(TRACKS, token, with(fullTrack(), "durationSeconds", 86400)).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        assertProblem(post(TRACKS, token, with(fullTrack(), "durationSeconds", 0)),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post(TRACKS, token, with(fullTrack(), "durationSeconds", 86401)),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post(TRACKS, token, with(fullTrack(), "durationSeconds", "long")),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertProblem(post(TRACKS, token, with(fullTrack(), "durationSeconds", 1.5)),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertProblem(post(TRACKS, token, with(fullTrack(), "durationSeconds", new BigInteger("99999999999999999999"))),
                HttpStatus.BAD_REQUEST, "bad_request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad\\u0000title", "bad\\ud800title"})
    void textPostgresCannotStoreIsABadRequest(String jsonEscapedTitle) {
        assertProblem(postJson(TRACKS, newUserToken(), "{\"title\":\"" + jsonEscapedTitle + "\",\"artist\":\"a\"}"),
                HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void storesEveryUnicodeCharacterThatIsLegal() {
        String title = "Ação 🎵 日本語";
        assertThat(newTrack(newUserToken(), title).get("title").asText()).isEqualTo(title);
    }

    @Test
    void aMalformedIdIsABadRequest() {
        assertProblem(get(TRACKS + "/not-a-uuid", newUserToken()), HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void anUnknownIdIsNotFound() {
        assertProblem(get(TRACKS + "/" + UUID.randomUUID(), newUserToken()), HttpStatus.NOT_FOUND, "not_found");
    }

    @Test
    void anotherUsersTrackLooksExactlyLikeAnUnknownOne() {
        String owner = newUserToken();
        String stranger = newUserToken();
        String id = newTrack(owner, "Mine").get("id").asText();
        Map<String, Object> update = with(fullTrack(), "version", 0);

        ResponseEntity<JsonNode> read = get(TRACKS + "/" + id, stranger);
        assertProblem(read, HttpStatus.NOT_FOUND, "not_found");
        assertProblem(put(TRACKS + "/" + id, stranger, update), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(delete(TRACKS + "/" + id, stranger), HttpStatus.NOT_FOUND, "not_found");

        UUID unknown = UUID.randomUUID();
        assertThat(get(TRACKS + "/" + unknown, stranger).getBody().get("detail"))
                .isEqualTo(read.getBody().get("detail"));

        assertThat(get(TRACKS, stranger).getBody().get("content")).isEmpty();
        assertThat(get(TRACKS + "/" + id, owner).getBody().get("title").asText()).isEqualTo("Mine");
        assertThat(get(TRACKS + "/" + id, owner).getBody().get("version").asLong()).isZero();
    }

    @Test
    void listIsPaged() {
        String token = newUserToken();
        for (int i = 0; i < 25; i++) {
            newTrack(token, "Track " + i);
        }

        ResponseEntity<JsonNode> first = get(TRACKS, token);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(first.getBody().get("content")).hasSize(20);
        JsonNode page = first.getBody().get("page");
        assertThat(page.get("size").asInt()).isEqualTo(20);
        assertThat(page.get("number").asInt()).isZero();
        assertThat(page.get("totalElements").asInt()).isEqualTo(25);
        assertThat(page.get("totalPages").asInt()).isEqualTo(2);

        assertThat(get(TRACKS + "?page=1", token).getBody().get("content")).hasSize(5);
        assertThat(get(TRACKS + "?size=5&page=4", token).getBody().get("content")).hasSize(5);
        assertThat(get(TRACKS + "?page=9", token).getBody().get("content")).isEmpty();
    }

    @Test
    void newestFirstByDefaultAndSortableByTheDocumentedKeys() {
        String token = newUserToken();
        newTrack(token, "b");
        newTrack(token, "c");
        newTrack(token, "a");

        assertThat(titles(get(TRACKS, token))).containsExactly("a", "c", "b");
        assertThat(titles(get(TRACKS + "?sort=title,asc", token))).containsExactly("a", "b", "c");
        assertThat(titles(get(TRACKS + "?sort=title,desc", token))).containsExactly("c", "b", "a");
        for (String key : List.of("artist", "album", "durationSeconds", "genre", "createdAt", "updatedAt")) {
            assertThat(get(TRACKS + "?sort=" + key, token).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
    }

    @Test
    void equalSortValuesStillPageWithoutRepeatsOrGaps() {
        String token = newUserToken();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            ids.add(newTrack(token, "same").get("id").asText());
        }

        List<String> seen = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            seen.addAll(get(TRACKS + "?sort=title&size=3&page=" + page, token)
                    .getBody().get("content").findValuesAsText("id"));
        }

        assertThat(seen).containsExactlyInAnyOrderElementsOf(ids);
        // Physical row order can hide a missing tie-break, so check the order itself. Random ids sort by chance 1 in 9!.
        assertThat(seen).isSorted();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sort=ownerId", "sort=id", "sort=passwordHash", "sort=title,sideways", "sort=owner.email"})
    void onlyDocumentedSortKeysAreAccepted(String query) {
        assertProblem(get(TRACKS + "?" + query, newUserToken()), HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void outOfRangePagingIsPinned() {
        String token = newUserToken();
        newTrack(token, "one");

        assertThat(get(TRACKS + "?page=-1", token).getBody().get("page").get("number").asInt()).isZero();
        assertThat(get(TRACKS + "?size=0", token).getBody().get("page").get("size").asInt()).isEqualTo(20);
        assertThat(get(TRACKS + "?size=abc", token).getBody().get("page").get("size").asInt()).isEqualTo(20);
        assertThat(get(TRACKS + "?size=5000", token).getBody().get("page").get("size").asInt()).isEqualTo(100);
        assertProblem(get(TRACKS + "?size=100&page=21474837", token), HttpStatus.BAD_REQUEST, "bad_request");
        assertThat(get(TRACKS + "?size=100&page=21474836", token).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void updateBumpsTheVersion() {
        String token = newUserToken();
        JsonNode track = post(TRACKS, token, fullTrack()).getBody();
        String path = TRACKS + "/" + track.get("id").asText();

        Map<String, Object> update = with(with(fullTrack(), "title", "Renamed"), "version", 0);
        update.remove("album");
        ResponseEntity<JsonNode> updated = put(path, token, update);

        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().get("title").asText()).isEqualTo("Renamed");
        assertThat(updated.getBody().get("album").isNull()).isTrue();
        assertThat(updated.getBody().get("version").asLong()).isEqualTo(1);
        assertThat(updated.getBody().get("createdAt")).isEqualTo(track.get("createdAt"));
        assertThat(Instant.parse(updated.getBody().get("updatedAt").asText()))
                .isAfter(Instant.parse(track.get("updatedAt").asText()));
        assertThat(get(path, token).getBody()).isEqualTo(updated.getBody());
    }

    @Test
    void updateRequiresAVersionAndValidates() {
        String token = newUserToken();
        String path = TRACKS + "/" + newTrack(token, "t").get("id").asText();

        ResponseEntity<JsonNode> noVersion = put(path, token, fullTrack());
        assertProblem(noVersion, HttpStatus.BAD_REQUEST, "validation_failed");
        assertThat(noVersion.getBody().get("errors").get(0).get("field").asText()).isEqualTo("version");

        assertProblem(put(path, token, with(with(fullTrack(), "title", " "), "version", 0)),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(put(path, token, with(fullTrack(), "version", 0.5)), HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void aStaleVersionIsRefused() {
        String token = newUserToken();
        String path = TRACKS + "/" + newTrack(token, "t").get("id").asText();
        Map<String, Object> update = with(fullTrack(), "version", 0);
        assertThat(put(path, token, update).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertProblem(put(path, token, update), HttpStatus.CONFLICT, "stale_version");
        assertProblem(put(path, token, with(fullTrack(), "version", 99)), HttpStatus.CONFLICT, "stale_version");
    }

    @Test
    void aPutThatChangesNothingKeepsTheVersion() {
        String token = newUserToken();
        JsonNode track = post(TRACKS, token, fullTrack()).getBody();
        String path = TRACKS + "/" + track.get("id").asText();

        ResponseEntity<JsonNode> same = put(path, token, with(fullTrack(), "version", 0));

        assertThat(same.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(same.getBody()).isEqualTo(track);
    }

    @Test
    void onlyOneOfManyRacingUpdatesWins() throws Exception {
        String token = newUserToken();
        String path = TRACKS + "/" + newTrack(token, "t").get("id").asText();
        List<Callable<ResponseEntity<JsonNode>>> updates = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Map<String, Object> update = with(with(fullTrack(), "title", "writer " + i), "version", 0);
            updates.add(() -> put(path, token, update));
        }

        int succeeded = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(updates.size())) {
            for (Future<ResponseEntity<JsonNode>> call : pool.invokeAll(updates)) {
                ResponseEntity<JsonNode> response = call.get();
                if (response.getStatusCode() == HttpStatus.OK) {
                    succeeded++;
                } else {
                    assertProblem(response, HttpStatus.CONFLICT, "stale_version");
                }
            }
        }

        assertThat(succeeded).isEqualTo(1);
        assertThat(get(path, token).getBody().get("version").asLong()).isEqualTo(1);
    }

    @Test
    void delete() {
        String token = newUserToken();
        String path = TRACKS + "/" + newTrack(token, "t").get("id").asText();

        assertThat(delete(path, token).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertProblem(get(path, token), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(delete(path, token), HttpStatus.NOT_FOUND, "not_found");
    }

    @Test
    void writingForAUserThatNoLongerExistsIsAConflictNotAServerError() {
        String token = newUserToken();
        String id = get("/api/v1/auth/me", token).getBody().get("id").asText();
        jdbc.update("delete from users where id = ?::uuid", id);

        assertProblem(post(TRACKS, token, fullTrack()), HttpStatus.CONFLICT, "conflict");
    }
}
