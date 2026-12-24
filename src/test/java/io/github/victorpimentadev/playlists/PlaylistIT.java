package io.github.victorpimentadev.playlists;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class PlaylistIT extends IntegrationTest {

    private static final String PLAYLISTS = "/api/v1/playlists";

    private JsonNode newPlaylist(String token, String name) {
        ResponseEntity<JsonNode> created = post(PLAYLISTS, token, Map.of("name", name));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return created.getBody();
    }

    private static String path(JsonNode playlist) {
        return PLAYLISTS + "/" + playlist.get("id").asText();
    }

    private static String member(JsonNode playlist, JsonNode track) {
        return path(playlist) + "/tracks/" + track.get("id").asText();
    }

    private static Map<String, Object> update(String name, String description, long version) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", description);
        body.put("version", version);
        return body;
    }

    private void assertNoContent(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private List<String> memberTitles(String token, JsonNode playlist) {
        return get(path(playlist) + "/tracks", token).getBody().get("content").findValuesAsText("title");
    }

    private long trackCount(String token, JsonNode playlist) {
        return get(path(playlist), token).getBody().get("trackCount").asLong();
    }

    @Test
    void createThenRead() {
        String token = newUserToken();

        ResponseEntity<JsonNode> created =
                post(PLAYLISTS, token, Map.of("name", "Road Trip", "description", "Long drives"));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode playlist = created.getBody();
        assertThat(created.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo(path(playlist));
        assertThat(playlist.get("name").asText()).isEqualTo("Road Trip");
        assertThat(playlist.get("description").asText()).isEqualTo("Long drives");
        assertThat(playlist.get("trackCount").asInt()).isZero();
        assertThat(playlist.get("version").asLong()).isZero();
        assertThat(playlist.has("ownerId")).isFalse();
        assertThat(get(path(playlist), token).getBody()).isEqualTo(playlist);
    }

    @Test
    void validatesNameAndDescription() {
        String token = newUserToken();

        assertThat(post(PLAYLISTS, token, Map.of("name", "x".repeat(150), "description", "y".repeat(500)))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertProblem(post(PLAYLISTS, token, Map.of("name", "x".repeat(151))),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post(PLAYLISTS, token, Map.of("name", "x", "description", "y".repeat(501))),
                HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post(PLAYLISTS, token, Map.of("name", "  ")), HttpStatus.BAD_REQUEST, "validation_failed");
        assertProblem(post(PLAYLISTS, token, Map.of()), HttpStatus.BAD_REQUEST, "validation_failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad\\u0000name", "bad\\ud800name"})
    void textPostgresCannotStoreIsABadRequest(String jsonEscapedName) {
        assertProblem(postJson(PLAYLISTS, newUserToken(), "{\"name\":\"" + jsonEscapedName + "\"}"),
                HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void listIsPagedAndSortable() {
        String token = newUserToken();
        newPlaylist(token, "b");
        newPlaylist(token, "c");
        newPlaylist(token, "a");

        ResponseEntity<JsonNode> list = get(PLAYLISTS, token);
        assertThat(list.getBody().get("content").findValuesAsText("name")).containsExactly("a", "c", "b");
        assertThat(list.getBody().get("page").get("totalElements").asInt()).isEqualTo(3);

        assertThat(get(PLAYLISTS + "?sort=name,asc&size=2", token).getBody().get("content")
                .findValuesAsText("name")).containsExactly("a", "b");
        assertThat(get(PLAYLISTS + "?sort=createdAt", token).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(PLAYLISTS + "?sort=updatedAt,desc", token).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sort=title", "sort=trackCount", "sort=ownerId", "sort=description", "sort=id"})
    void onlyDocumentedSortKeysAreAccepted(String query) {
        assertProblem(get(PLAYLISTS + "?" + query, newUserToken()), HttpStatus.BAD_REQUEST, "bad_request");
    }

    @Test
    void updateChecksTheVersion() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "before");
        JsonNode track = newTrack(token, "t");
        assertNoContent(put(member(playlist, track), token, null));

        ResponseEntity<JsonNode> updated = put(path(playlist), token, update("after", null, 0));

        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().get("name").asText()).isEqualTo("after");
        assertThat(updated.getBody().get("version").asLong()).isEqualTo(1);
        assertThat(updated.getBody().get("trackCount").asInt()).isEqualTo(1);
        assertProblem(put(path(playlist), token, update("again", null, 0)), HttpStatus.CONFLICT, "stale_version");

        ResponseEntity<JsonNode> noVersion = put(path(playlist), token, Map.of("name", "again"));
        assertProblem(noVersion, HttpStatus.BAD_REQUEST, "validation_failed");
        assertThat(noVersion.getBody().get("errors").get(0).get("field").asText()).isEqualTo("version");
    }

    @Test
    void onlyOneOfManyRacingUpdatesWins() throws Exception {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        List<Callable<ResponseEntity<JsonNode>>> updates = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Map<String, Object> body = update("writer " + i, null, 0);
            updates.add(() -> put(path(playlist), token, body));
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
    }

    @Test
    void tracksKeepTheOrderTheyWereAdded() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        JsonNode first = newTrack(token, "z first");
        JsonNode second = newTrack(token, "m second");
        JsonNode third = newTrack(token, "a third");

        assertNoContent(put(member(playlist, first), token, null));
        assertNoContent(put(member(playlist, second), token, null));
        assertNoContent(put(member(playlist, third), token, null));

        assertThat(memberTitles(token, playlist)).containsExactly("z first", "m second", "a third");
        assertThat(trackCount(token, playlist)).isEqualTo(3);
    }

    @Test
    void addingIsIdempotentAndKeepsThePosition() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        JsonNode first = newTrack(token, "first");
        JsonNode second = newTrack(token, "second");
        assertNoContent(put(member(playlist, first), token, null));
        assertNoContent(put(member(playlist, second), token, null));

        assertNoContent(put(member(playlist, first), token, null));

        assertThat(memberTitles(token, playlist)).containsExactly("first", "second");
    }

    @Test
    void removingIsIdempotent() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        JsonNode track = newTrack(token, "t");
        assertNoContent(put(member(playlist, track), token, null));

        assertNoContent(delete(member(playlist, track), token));
        assertNoContent(delete(member(playlist, track), token));
        assertNoContent(delete(path(playlist) + "/tracks/" + UUID.randomUUID(), token));

        assertThat(trackCount(token, playlist)).isZero();
    }

    @Test
    void membershipDoesNotTouchMetadata() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        JsonNode track = newTrack(token, "t");

        assertNoContent(put(member(playlist, track), token, null));
        JsonNode afterAdd = get(path(playlist), token).getBody();
        assertThat(afterAdd.get("version")).isEqualTo(playlist.get("version"));
        assertThat(afterAdd.get("updatedAt")).isEqualTo(playlist.get("updatedAt"));
        assertThat(afterAdd.get("trackCount").asInt()).isEqualTo(1);

        assertNoContent(delete(member(playlist, track), token));
        assertThat(get(path(playlist), token).getBody()).isEqualTo(playlist);
    }

    @Test
    void membershipNeedsAnExistingOwnedPlaylistAndTrack() {
        String owner = newUserToken();
        String stranger = newUserToken();
        JsonNode playlist = newPlaylist(owner, "p");
        JsonNode track = newTrack(owner, "t");
        JsonNode strangersTrack = newTrack(stranger, "theirs");
        JsonNode strangersPlaylist = newPlaylist(stranger, "theirs");

        assertProblem(put(path(playlist) + "/tracks/" + UUID.randomUUID(), owner, null),
                HttpStatus.NOT_FOUND, "not_found");
        assertProblem(put(PLAYLISTS + "/" + UUID.randomUUID() + "/tracks/" + track.get("id").asText(), owner, null),
                HttpStatus.NOT_FOUND, "not_found");
        assertProblem(delete(PLAYLISTS + "/" + UUID.randomUUID() + "/tracks/" + track.get("id").asText(), owner),
                HttpStatus.NOT_FOUND, "not_found");

        assertProblem(put(member(playlist, strangersTrack), owner, null), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(put(member(strangersPlaylist, track), owner, null), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(delete(member(strangersPlaylist, strangersTrack), owner), HttpStatus.NOT_FOUND, "not_found");

        assertThat(trackCount(owner, playlist)).isZero();
        assertThat(trackCount(stranger, strangersPlaylist)).isZero();
    }

    @Test
    void anotherUsersPlaylistLooksExactlyLikeAnUnknownOne() {
        String owner = newUserToken();
        String stranger = newUserToken();
        JsonNode playlist = newPlaylist(owner, "mine");

        assertProblem(get(path(playlist), stranger), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(get(path(playlist) + "/tracks", stranger), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(put(path(playlist), stranger, update("stolen", null, 0)), HttpStatus.NOT_FOUND, "not_found");
        assertProblem(delete(path(playlist), stranger), HttpStatus.NOT_FOUND, "not_found");
        assertThat(get(path(playlist), stranger).getBody().get("detail"))
                .isEqualTo(get(PLAYLISTS + "/" + UUID.randomUUID(), stranger).getBody().get("detail"));
        assertThat(get(PLAYLISTS, stranger).getBody().get("content")).isEmpty();
        assertThat(get(path(playlist), owner).getBody()).isEqualTo(playlist);
    }

    @Test
    void playlistTracksArePagedAndCannotBeSorted() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        for (int i = 0; i < 5; i++) {
            assertNoContent(put(member(playlist, newTrack(token, "track " + i)), token, null));
        }

        JsonNode page = get(path(playlist) + "/tracks?size=2&page=1", token).getBody();
        assertThat(page.get("content").findValuesAsText("title")).containsExactly("track 2", "track 3");
        assertThat(page.get("page").get("totalElements").asInt()).isEqualTo(5);
        assertThat(page.get("page").get("totalPages").asInt()).isEqualTo(3);

        assertProblem(get(path(playlist) + "/tracks?sort=title", token), HttpStatus.BAD_REQUEST, "bad_request");
        assertProblem(get(path(playlist) + "/tracks?size=100&page=21474837", token),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertProblem(get(PLAYLISTS + "/" + UUID.randomUUID() + "/tracks", token), HttpStatus.NOT_FOUND, "not_found");
    }

    @Test
    void aTrackInAPlaylistAndANonEmptyPlaylistCannotBeDeleted() {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        JsonNode track = newTrack(token, "t");
        assertNoContent(put(member(playlist, track), token, null));

        assertProblem(delete("/api/v1/tracks/" + track.get("id").asText(), token), HttpStatus.CONFLICT, "track_in_use");
        assertProblem(delete(path(playlist), token), HttpStatus.CONFLICT, "playlist_not_empty");

        assertNoContent(delete(member(playlist, track), token));
        assertNoContent(delete(path(playlist), token));
        assertProblem(get(path(playlist), token), HttpStatus.NOT_FOUND, "not_found");
        assertNoContent(delete("/api/v1/tracks/" + track.get("id").asText(), token));
    }

    @Test
    void concurrentAddsOfTheSameTrackAllSucceedOnce() throws Exception {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");
        JsonNode track = newTrack(token, "t");

        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (Future<ResponseEntity<JsonNode>> call : pool.invokeAll(Collections.nCopies(8,
                    (Callable<ResponseEntity<JsonNode>>) () -> put(member(playlist, track), token, null)))) {
                assertNoContent(call.get());
            }
        }

        assertThat(trackCount(token, playlist)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from playlist_tracks where playlist_id = ?::uuid",
                Integer.class, playlist.get("id").asText())).isEqualTo(1);
    }

    @Test
    void racingAnAddAgainstADeleteNeverBreaksTheServerOrTheData() throws Exception {
        String token = newUserToken();
        JsonNode playlist = newPlaylist(token, "p");

        for (int round = 0; round < 20; round++) {
            JsonNode track = newTrack(token, "t" + round);
            String trackPath = "/api/v1/tracks/" + track.get("id").asText();
            List<Callable<ResponseEntity<JsonNode>>> race = List.of(
                    () -> put(member(playlist, track), token, null),
                    () -> delete(trackPath, token));
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                List<Future<ResponseEntity<JsonNode>>> calls = pool.invokeAll(race);
                HttpStatus add = HttpStatus.valueOf(calls.get(0).get().getStatusCode().value());
                HttpStatus remove = HttpStatus.valueOf(calls.get(1).get().getStatusCode().value());

                assertThat(add).isIn(HttpStatus.NO_CONTENT, HttpStatus.NOT_FOUND, HttpStatus.CONFLICT);
                assertThat(remove).isIn(HttpStatus.NO_CONTENT, HttpStatus.CONFLICT);

                boolean deleted = get(trackPath, token).getStatusCode() == HttpStatus.NOT_FOUND;
                assertThat(deleted).isEqualTo(remove == HttpStatus.NO_CONTENT);
                assertThat(add == HttpStatus.NO_CONTENT && deleted).isFalse();
            }
        }
    }
}
